import Foundation
import CallKit
import AVFoundation

// MARK: - Group call VoIP pushes (docs/GROUP_CALLS_SPEC.md §4, §9 "iPhone safety")
//
// `send-group-call-push` sends this iOS VoIP payload (no `call_id` key, on purpose):
//   { "type": "group_call", "kind": "group", "group_call_id": "<id>", "caller_id": "<id>",
//     "caller_name": "Ana", "video": true, "participants": ["Ben", "Chloe"] }
//
// CallKitManager.pushRegistry(_:didReceiveIncomingPushWith:) calls `handleIfGroupPush` FIRST.
// It returns false for every other payload (1-on-1 pushes have no "type"/"kind" key), and the
// 1-on-1 code then runs exactly as before.
//
// For a group payload it ALWAYS reports a call to CallKit before calling PushKit's completion
// (iOS terminates apps that receive a VoIP push without reporting a call):
//   - flag OFF, or the payload has no group_call_id: report, then end it at once as "unanswered".
//     No ringing screen stays up and nothing touches the network.
//   - flag ON: report a ringing CallKit call with a NEW UUID (one CallKit call per group call;
//     `supportsGrouping` stays false). Answer -> join the group call (never the 1-on-1
//     `answerCall`). Decline -> `declined`. If I'm already in a call, or the invite is gone
//     (call ended / someone else answered on another device), the CallKit call is ended.
//
// It uses its OWN CXProvider, created lazily on the first group push, so the 1-on-1 provider,
// its delegate and its UUID map in CallKitManager are untouched.

final class GroupCallPushRouter: NSObject {
    static let shared = GroupCallPushRouter()

    private struct Entry {
        let groupCallId: String
        let isVideo: Bool
    }

    private let lock = NSLock()
    private var entries: [UUID: Entry] = [:]
    private var providerStorage: CXProvider?
    private let callController = CXCallController()

    private override init() {
        super.init()
    }

    /// Created on first use only (never at launch).
    private var provider: CXProvider {
        lock.lock(); defer { lock.unlock() }
        if let existing = providerStorage { return existing }
        let config = CXProviderConfiguration()
        config.supportsVideo = true
        config.maximumCallGroups = 1
        config.maximumCallsPerCallGroup = 1
        config.supportedHandleTypes = [.generic]
        let created = CXProvider(configuration: config)
        created.setDelegate(self, queue: nil)
        providerStorage = created
        return created
    }

    private func entry(for uuid: UUID) -> Entry? {
        lock.lock(); defer { lock.unlock() }
        return entries[uuid]
    }

    private func setEntry(_ entry: Entry?, for uuid: UUID) {
        lock.lock(); defer { lock.unlock() }
        entries[uuid] = entry
    }

    private func uuid(forGroupCall id: String) -> UUID? {
        lock.lock(); defer { lock.unlock() }
        return entries.first { $0.value.groupCallId == id }?.key
    }

    // MARK: - PushKit entry point

    /// True if the payload is a group-call push. Group payloads carry "type": "group_call"
    /// (and "kind": "group"); 1-on-1 payloads carry neither key.
    static func isGroupPush(_ payload: [AnyHashable: Any]) -> Bool {
        (payload["type"] as? String) == "group_call" || (payload["kind"] as? String) == "group"
    }

    /// Returns false (and does nothing) for 1-on-1 pushes. For group pushes it reports a call to
    /// CallKit and then calls `completion` exactly once, and returns true.
    func handleIfGroupPush(_ payload: [AnyHashable: Any], completion: @escaping () -> Void) -> Bool {
        guard Self.isGroupPush(payload) else { return false }

        let groupCallId = (payload["group_call_id"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        let callerName = (payload["caller_name"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "Let Talk"
        let isVideo = (payload["video"] as? Bool) ?? false
        let participants = (payload["participants"] as? [String]) ?? []
        let accept = GroupCallsFeature.isEnabled && groupCallId != nil

        let uuid = UUID()
        let update = CXCallUpdate()
        let title = participants.isEmpty ? callerName : "\(callerName) + \(participants.count)"
        update.remoteHandle = CXHandle(type: .generic, value: title)
        update.localizedCallerName = title
        update.hasVideo = isVideo
        update.supportsHolding = false
        update.supportsGrouping = false
        update.supportsUngrouping = false
        update.supportsDTMF = false

        if accept, let groupCallId {
            setEntry(Entry(groupCallId: groupCallId, isVideo: isVideo), for: uuid)
        }
        let provider = self.provider
        provider.reportNewIncomingCall(with: uuid, update: update) { [weak self] error in
            if error != nil {
                // iOS refused (Do Not Disturb, blocked, already ringing): nothing is on screen.
                self?.setEntry(nil, for: uuid)
            } else if !accept {
                // Group calls are off in this build: end the reported call straight away.
                provider.reportCall(with: uuid, endedAt: nil, reason: .unanswered)
            } else if let groupCallId {
                self?.afterReport(uuid: uuid, groupCallId: groupCallId)
            }
            completion()
        }
        return true
    }

    /// The CallKit call is up: end it if I'm busy, else mark the invite as ringing and stop
    /// ringing when the invite goes away.
    private func afterReport(uuid: UUID, groupCallId: String) {
        Task { @MainActor [weak self] in
            guard let self else { return }
            GroupSignalingService.shared.markAnnounced(groupCallId)   // no second in-app ring
            if GroupCallManager.shared.isBusy || WebRTCCallManager.shared.isBusy {
                // Leave the invite as "invited" (it times out), like the in-app poll does.
                self.endReported(uuid: uuid, reason: .unanswered)
                return
            }
            try? await GroupSignalingService.shared.setState(callId: groupCallId, state: .ringing)
            self.stopRingingWhenInviteGoes(uuid: uuid, groupCallId: groupCallId)
        }
    }

    private func stopRingingWhenInviteGoes(uuid: UUID, groupCallId: String) {
        Task { [weak self] in
            for _ in 0..<23 {   // ~46 s, the invite's lifetime
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                guard let self, self.entry(for: uuid) != nil else { return }
                let joinedHere = await MainActor.run { GroupCallManager.shared.callId == groupCallId && GroupCallManager.shared.isBusy }
                if joinedHere { return }
                guard let me = AuthManager.shared.currentUserId?.lowercased(),
                      let roster = await GroupSignalingService.shared.roster(callId: groupCallId) else { continue }
                let mine = roster.members.first { $0.userId == me }?.state
                if roster.endedAt != nil || (mine != nil && mine != .invited && mine != .ringing) {
                    self.endReported(uuid: uuid, reason: .remoteEnded)
                    return
                }
            }
            guard let self, self.entry(for: uuid) != nil else { return }
            let joinedHere = await MainActor.run { GroupCallManager.shared.callId == groupCallId && GroupCallManager.shared.isBusy }
            if !joinedHere {
                try? await GroupSignalingService.shared.setState(callId: groupCallId, state: .missed)
                self.endReported(uuid: uuid, reason: .unanswered)
            }
        }
    }

    private func endReported(uuid: UUID, reason: CXCallEndedReason) {
        setEntry(nil, for: uuid)
        provider.reportCall(with: uuid, endedAt: nil, reason: reason)
    }

    // MARK: - Called by the group call engine / UI

    /// The group call is over in the app: close the iPhone's call UI too.
    func reportEnded(groupCallId: String) {
        guard let uuid = uuid(forGroupCall: groupCallId) else { return }
        endReported(uuid: uuid, reason: .remoteEnded)
    }

    /// In-app Accept while the CallKit banner is also up: answer through CallKit so it closes.
    /// Returns false when CallKit isn't showing this call.
    func answerIfShowing(groupCallId: String) -> Bool {
        guard let uuid = uuid(forGroupCall: groupCallId) else { return false }
        callController.request(CXTransaction(action: CXAnswerCallAction(call: uuid))) { error in
            if error != nil {
                Task { @MainActor in
                    let video = GroupCallManager.shared.isVideoCall
                    await GroupCallManager.shared.joinExisting(callId: groupCallId, isVideo: video)
                }
            }
        }
        return true
    }
}

// MARK: - CXProviderDelegate

extension GroupCallPushRouter: CXProviderDelegate {
    func providerDidReset(_ provider: CXProvider) {
        lock.lock(); entries.removeAll(); lock.unlock()
    }

    func provider(_ provider: CXProvider, perform action: CXAnswerCallAction) {
        guard let entry = entry(for: action.callUUID) else {
            action.fail()
            return
        }
        Task { @MainActor in
            // Woken from a closed app: wait (up to ~6 s) for the signed-in user to load.
            var waited = 0
            while AuthManager.shared.currentUserId == nil && waited < 30 {
                try? await Task.sleep(nanoseconds: 200_000_000)
                waited += 1
            }
            guard AuthManager.shared.currentUserId != nil, !WebRTCCallManager.shared.isBusy else {
                action.fail()
                return
            }
            GroupCallCoordinator.shared.prepareForAnsweredCall()
            await GroupCallManager.shared.joinExisting(callId: entry.groupCallId, isVideo: entry.isVideo)
            if GroupCallManager.shared.isBusy {
                action.fulfill()
            } else {
                action.fail()
            }
        }
    }

    func provider(_ provider: CXProvider, perform action: CXEndCallAction) {
        let entry = entry(for: action.callUUID)
        setEntry(nil, for: action.callUUID)
        Task { @MainActor in
            if let entry {
                let manager = GroupCallManager.shared
                if manager.callId == entry.groupCallId && (manager.status == .active || manager.status == .joining) {
                    await manager.leave()
                } else if manager.callId == entry.groupCallId && manager.status == .incoming {
                    await manager.decline()
                } else {
                    try? await GroupSignalingService.shared.setState(callId: entry.groupCallId, state: .declined)
                }
            }
            action.fulfill()
        }
    }

    func provider(_ provider: CXProvider, perform action: CXSetMutedCallAction) {
        let muted = action.isMuted
        Task { @MainActor in GroupCallManager.shared.setMuted(muted) }
        action.fulfill()
    }

    func provider(_ provider: CXProvider, didActivate audioSession: AVAudioSession) {}
    func provider(_ provider: CXProvider, didDeactivate audioSession: AVAudioSession) {}
}
