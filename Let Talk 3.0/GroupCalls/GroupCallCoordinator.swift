import Foundation
import Combine
import SwiftUI
import UIKit

// MARK: - Group call coordinator
//
// - Starts the incoming-invite poll and registers this install in `group_call_devices`
//   (only when the flag is on, once the main screen appears).
// - Shows the group call screen in its OWN window above the app (same approach as the 1-on-1
//   CallCoordinator, so it appears above sheets), and removes it when the call is over.
// - "Add person" during a 1-on-1 call and joining when the 1-on-1 partner added someone
//   (spec §6). On iPhone only one call engine runs at a time, so the 1-on-1 call is ended just
//   before group media starts (a short pause of about a second instead of two engines at once).
// - Keeps 1-on-1 and group calls from overlapping: a 1-on-1 ring during a group call is
//   declined; answering or placing a 1-on-1 call leaves the group call.

@MainActor
final class GroupCallCoordinator: ObservableObject {
    static let shared = GroupCallCoordinator()

    private var started = false
    private var cancellables = Set<AnyCancellable>()
    private var window: UIWindow?
    private var registerTask: Task<Void, Never>?

    private init() {}

    // MARK: - Start / stop (main screen appears / user signs out)

    func startIfNeeded() {
        guard GroupCallsFeature.isEnabled, !started, AuthManager.shared.currentUserId != nil else { return }
        started = true
        observe()
        GroupSignalingService.shared.startWatchingInvites { roster in
            GroupCallManager.shared.handleInvite(roster)
        }
        // Register now, and again a little later in case PushKit hands over its token after launch.
        registerTask?.cancel()
        registerTask = Task {
            await GroupSignalingService.shared.registerDevice()
            try? await Task.sleep(nanoseconds: 20_000_000_000)
            guard !Task.isCancelled else { return }
            await GroupSignalingService.shared.registerDevice()
        }
    }

    /// Called just before sign-out (while the session can still delete the device row).
    func stopForSignOut() async {
        guard GroupCallsFeature.isEnabled else { return }
        registerTask?.cancel()
        GroupSignalingService.shared.stopWatchingInvites()
        if GroupCallManager.shared.isBusy { await GroupCallManager.shared.leave() }
        await GroupSignalingService.shared.unregisterDevice()
        started = false
    }

    /// CallKit answered a group call (maybe from a closed app, before the main screen exists).
    func prepareForAnsweredCall() {
        guard GroupCallsFeature.isEnabled else { return }
        observe()
    }

    private func observe() {
        guard cancellables.isEmpty else { return }
        GroupCallManager.shared.$status
            .receive(on: DispatchQueue.main)
            .sink { [weak self] status in self?.updateWindow(status) }
            .store(in: &cancellables)

        WebRTCCallManager.shared.$callStatus
            .receive(on: DispatchQueue.main)
            .sink { status in
                guard GroupCallManager.shared.isBusy else { return }
                switch status {
                case .incoming:
                    // Busy in a group call: decline the 1-on-1 ring.
                    Task { await WebRTCCallManager.shared.rejectCall() }
                case .answering, .initiating:
                    // The user chose a 1-on-1 call (e.g. answered it on the lock screen).
                    Task { await GroupCallManager.shared.leave() }
                default:
                    break
                }
            }
            .store(in: &cancellables)
    }

    // MARK: - Window

    private func updateWindow(_ status: GroupCallManager.Status) {
        guard status != .idle else {
            window?.isHidden = true
            window = nil
            return
        }
        guard window == nil, let scene = activeScene() else { return }
        let root = GroupCallView()
            .environmentObject(AuthManager.shared)
            .environmentObject(SettingsManager.shared)
            .appLanguage(SettingsManager.shared.settings.language)
        let host = UIHostingController(rootView: AnyView(root))
        host.view.backgroundColor = .black
        let newWindow = UIWindow(windowScene: scene)
        newWindow.windowLevel = .alert + 1
        newWindow.rootViewController = host
        newWindow.makeKeyAndVisible()
        window = newWindow
    }

    private func activeScene() -> UIWindowScene? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        return scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
    }

    // MARK: - New group call (Contacts)

    func startNewGroupCall(with userIds: [String], isVideo: Bool) async throws {
        guard GroupCallsFeature.isEnabled else { throw GroupCallError.disabled }
        guard !WebRTCCallManager.shared.isBusy else { throw GroupCallError.busy }
        try await requireSupport(userIds)
        startIfNeeded()
        observe()
        try await GroupCallManager.shared.startNewCall(invitees: userIds, isVideo: isVideo)
    }

    /// Throws `.needsUpdate(name)` for the first person without a group-capable install.
    func requireSupport(_ userIds: [String]) async throws {
        let supported = await GroupSignalingService.shared.supported(userIds)
        for id in userIds where !supported.contains(id.lowercased()) {
            let name = (try? await DatabaseManager.shared.getUser(id: id))?.name ?? L("group.someone")
            throw GroupCallError.needsUpdate(name)
        }
    }

    // MARK: - "Add person" during a 1-on-1 call (spec §6, adder side)

    /// The 1-on-1 partner of the call that's connected now, or nil.
    var oneToOnePartner: String? {
        let manager = WebRTCCallManager.shared
        guard manager.callStatus == .connected, let call = manager.currentCall,
              let me = AuthManager.shared.currentUserId?.lowercased() else { return nil }
        let ids = [call.callerId, call.calleeId].map { $0.lowercased() }.filter { !$0.isEmpty && $0 != me }
        return ids.first
    }

    func addPersonToOneToOneCall(_ newUserId: String) async throws {
        guard GroupCallsFeature.isEnabled else { throw GroupCallError.disabled }
        guard !GroupCallManager.shared.isBusy else { throw GroupCallError.busy }
        let oneToOne = WebRTCCallManager.shared
        guard let partner = oneToOnePartner, let oneToOneId = oneToOne.currentCall?.id else {
            throw GroupCallError.server("not connected")
        }
        guard newUserId.lowercased() != partner else { throw GroupCallError.noInvitees }
        try await requireSupport([partner, newUserId])
        startIfNeeded()
        observe()

        let isVideo = oneToOne.isVideoEnabled
        let language = GroupTranslationSession.shared.myLanguage.code
        // 1. Create the group call (I'm the host, already joined) without starting media yet.
        let groupId = try await GroupSignalingService.shared.createCall(invitees: [partner, newUserId], isVideo: isVideo,
                                                                         fromCallId: oneToOneId, language: language)
        GroupSignalingService.shared.markAnnounced(groupId)
        Task { await GroupSignalingService.shared.ring(callId: groupId) }
        // 2. Tell my partner over the 1-on-1 channel: {"type":"group","call_id":"<id>"}.
        if let data = try? JSONSerialization.data(withJSONObject: ["type": "group", "call_id": groupId]) {
            oneToOne.sendData(data)
        }
        // 3. Wait up to 15 s for my partner to join the group call.
        var partnerJoined = false
        for _ in 0..<15 {
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            if let roster = await GroupSignalingService.shared.roster(callId: groupId),
               roster.members.contains(where: { $0.userId == partner && $0.state == .joined }) {
                partnerJoined = true
                break
            }
            if !oneToOne.isBusy { break }   // the 1-on-1 call ended meanwhile
        }
        guard partnerJoined else {
            // Keep the 1-on-1 call; leave the group call.
            try? await GroupSignalingService.shared.setState(callId: groupId, state: .left)
            throw GroupCallError.server("partner did not join")
        }
        // 4. One engine at a time: end the 1-on-1 call, then start group media. My partner's
        //    offer is already waiting in group_call_signals and is answered right away.
        if oneToOne.isBusy { await oneToOne.endCall() }
        await GroupCallManager.shared.resumeHostedCall(callId: groupId, isVideo: isVideo)
    }

    // MARK: - My 1-on-1 partner added someone (spec §6, receiver side)

    func joinFromUpgrade(groupCallId: String) {
        guard GroupCallsFeature.isEnabled, !GroupCallManager.shared.isBusy else { return }
        startIfNeeded()
        observe()
        let oneToOne = WebRTCCallManager.shared
        let isVideo = oneToOne.isVideoEnabled
        Task {
            if oneToOne.isBusy { await oneToOne.endCall() }
            await GroupCallManager.shared.joinExisting(callId: groupCallId, isVideo: isVideo)
        }
    }
}

// MARK: - Hook for the 1-on-1 data channel

enum GroupCallUpgrade {
    /// Called by WebRTCCallManager for every 1-on-1 data-channel message, on WebRTC's thread.
    /// Returns false (and does nothing) when group calls are off or the packet isn't
    /// {"type":"group","call_id":"…"}, so 1-on-1 handling continues exactly as before.
    static func handleOneToOnePacket(_ data: Data) -> Bool {
        guard GroupCallsFeature.isEnabled else { return false }
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              (object["type"] as? String) == "group",
              let groupCallId = object["call_id"] as? String, !groupCallId.isEmpty else { return false }
        Task { @MainActor in GroupCallCoordinator.shared.joinFromUpgrade(groupCallId: groupCallId) }
        return true
    }
}
