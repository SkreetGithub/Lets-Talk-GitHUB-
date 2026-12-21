import Foundation
import Supabase

// MARK: - Group call signaling (docs/GROUP_CALLS_SPEC.md §1, §2)
//
// Talks ONLY to the new tables and functions: group_calls, group_call_participants,
// group_call_signals, group_call_devices, create_group_call, invite_to_group_call,
// set_group_call_state, group_calls_supported and the `send-group-call-push` Edge Function.
// It never reads or writes `calls`, `call_signals` or `push_tokens`, and it does nothing at all
// while `GroupCallsFeature.isEnabled` is false.
//
// Every call is failure-tolerant: a missing table (migration not applied), a dropped request or
// an undecodable row is logged in Debug builds and treated as "nothing new".

enum GroupMemberState: String, Codable {
    case invited, ringing, joined, declined, left, missed
}

enum GroupSignalType: String, Codable {
    case offer, answer, iceCandidate, bye
}

struct GroupMember: Equatable {
    let userId: String
    let state: GroupMemberState
    let language: String?
    let invitedAt: Date?
    let joinedAt: Date?
}

struct GroupRoster: Equatable {
    let callId: String
    let hostId: String
    let isVideo: Bool
    let endedAt: Date?
    let members: [GroupMember]
}

struct GroupSignal {
    let id: String
    let callId: String
    let fromId: String
    let toId: String
    let type: GroupSignalType
    let sdp: String?
    let candidate: String?
    let sdpMLineIndex: Int32?
    let sdpMid: String?
}

enum GroupCallError: Error, LocalizedError {
    case disabled
    case notSignedIn
    case full
    case ended
    case noInvitees
    case blocked
    case needsUpdate(String)
    case busy
    case server(String)

    var errorDescription: String? {
        switch self {
        case .disabled: return L("group.error.generic")
        case .notSignedIn: return L("group.error.signin")
        case .full: return L("group.error.full")
        case .ended: return L("group.error.ended")
        case .noInvitees: return L("group.error.noInvitees")
        case .blocked: return L("group.error.noInvitees")
        case .needsUpdate(let name): return String(format: L("group.error.needsUpdate"), name)
        case .busy: return L("group.error.busy")
        case .server: return L("group.error.generic")
        }
    }

    /// Maps the database function errors (GROUP_FULL:4, GROUP_ENDED, …) to friendly messages.
    static func from(_ error: Error) -> GroupCallError {
        if let known = error as? GroupCallError { return known }
        let text = "\(error) \(error.localizedDescription)"
        if text.contains("GROUP_FULL") { return .full }
        if text.contains("GROUP_ENDED") { return .ended }
        if text.contains("GROUP_NO_INVITEES") { return .noInvitees }
        if text.contains("GROUP_BLOCKED") { return .blocked }
        return .server(text)
    }
}

final class GroupSignalingService {
    static let shared = GroupSignalingService()

    private let client = SupabaseManager.client
    private let deviceIdKey = "lettalk.deviceId.v1"
    /// How long an invite rings (spec §2, §4).
    static let inviteMaxAge: TimeInterval = 45

    private let lock = NSLock()
    private var incomingTask: Task<Void, Never>?
    private var announcedInvites: Set<String> = []

    private init() {}

    private var me: String? { AuthManager.shared.currentUserId?.lowercased() }

    private func withLock<T>(_ body: () -> T) -> T {
        lock.lock(); defer { lock.unlock() }
        return body()
    }

    // MARK: - Device registration (spec §1 "Device registration")

    /// A random id kept for this install (never the vendor id), stored in UserDefaults.
    var deviceId: String {
        if let existing = UserDefaults.standard.string(forKey: deviceIdKey), !existing.isEmpty { return existing }
        let fresh = UUID().uuidString.uppercased()
        UserDefaults.standard.set(fresh, forKey: deviceIdKey)
        return fresh
    }

    private struct DeviceRow: Encodable {
        let device_id: String
        let user_id: String
        let platform: String
        let app_version: String
        let voip_token: String?
        let updated_at: String
    }

    /// Marks this install as group-capable. Stores THIS install's PushKit token (the same token
    /// CallKitManager keeps in UserDefaults) so `send-group-call-push` can ring it.
    /// Runs only when the flag is on; failures are ignored (the in-app poll still rings).
    func registerDevice() async {
        guard GroupCallsFeature.isEnabled, let me else { return }
        let token = UserDefaults.standard.string(forKey: "voipPushToken")
        let row = DeviceRow(device_id: deviceId, user_id: me, platform: "ios",
                            app_version: GroupCallsFeature.appVersion, voip_token: token,
                            updated_at: ISO8601DateFormatter().string(from: Date()))
        do {
            _ = try await client.from("group_call_devices").upsert(row).execute()
        } catch {
            debugLog("[group] device registration failed: \(error)")
        }
    }

    /// Removes this install's row (sign-out). Best effort; never throws.
    func unregisterDevice() async {
        guard GroupCallsFeature.isEnabled else { return }
        guard let stored = UserDefaults.standard.string(forKey: deviceIdKey) else { return }
        do {
            _ = try await client.from("group_call_devices").delete().eq("device_id", value: stored).execute()
        } catch {
            debugLog("[group] device unregister failed: \(error)")
        }
    }

    // MARK: - RPCs

    private struct CreateParams: Encodable {
        let p_invitees: [String]
        let p_kind: String
        let p_from_call_id: String?
        let p_language: String?
    }

    func createCall(invitees: [String], isVideo: Bool, fromCallId: String?, language: String?) async throws -> String {
        guard GroupCallsFeature.isEnabled else { throw GroupCallError.disabled }
        guard me != nil else { throw GroupCallError.notSignedIn }
        let params = CreateParams(p_invitees: invitees.map { $0.lowercased() }, p_kind: isVideo ? "video" : "audio",
                                  p_from_call_id: fromCallId, p_language: language)
        do {
            let response = try await client.rpc("create_group_call", params: params).execute()
            guard let id = Self.decodeText(response.data), !id.isEmpty else { throw GroupCallError.server("no id") }
            return id
        } catch {
            throw GroupCallError.from(error)
        }
    }

    private struct InviteParams: Encodable {
        let p_call_id: String
        let p_user_id: String
    }

    func invite(callId: String, userId: String) async throws {
        guard GroupCallsFeature.isEnabled else { throw GroupCallError.disabled }
        do {
            _ = try await client.rpc("invite_to_group_call", params: InviteParams(p_call_id: callId, p_user_id: userId.lowercased())).execute()
        } catch {
            throw GroupCallError.from(error)
        }
    }

    private struct StateParams: Encodable {
        let p_call_id: String
        let p_state: String
        let p_language: String?
    }

    /// Returns true when the server says the call has ended.
    @discardableResult
    func setState(callId: String, state: GroupMemberState, language: String? = nil) async throws -> Bool {
        guard GroupCallsFeature.isEnabled else { throw GroupCallError.disabled }
        do {
            let response = try await client.rpc("set_group_call_state",
                                                params: StateParams(p_call_id: callId, p_state: state.rawValue, p_language: language)).execute()
            return Self.decodeText(response.data) == "ended"
        } catch {
            throw GroupCallError.from(error)
        }
    }

    private struct SupportedParams: Encodable { let p_user_ids: [String] }

    /// Which of these users have a group-capable install. Empty on any failure.
    func supported(_ userIds: [String]) async -> Set<String> {
        guard GroupCallsFeature.isEnabled, !userIds.isEmpty else { return [] }
        do {
            let response = try await client.rpc("group_calls_supported",
                                                params: SupportedParams(p_user_ids: userIds.map { $0.lowercased() })).execute()
            let ids = (try? JSONDecoder().decode([String].self, from: response.data)) ?? []
            return Set(ids.map { $0.lowercased() })
        } catch {
            debugLog("[group] supported check failed: \(error)")
            return []
        }
    }

    // MARK: - Ringing apps that are closed (spec §4)

    private struct RingRequest: Encodable { let call_id: String }
    private struct RingResponse: Decodable { let sent: Bool? }

    /// Best effort: the function may not be deployed yet; the in-app poll still rings.
    func ring(callId: String) async {
        guard GroupCallsFeature.isEnabled else { return }
        do {
            let _: RingResponse = try await Backend.call("send-group-call-push", body: RingRequest(call_id: callId))
        } catch {
            debugLog("[group] send-group-call-push unavailable: \(error)")
        }
    }

    // MARK: - Reads

    private struct CallRow: Decodable {
        let id: String
        let host_id: String
        let kind: String?
        let ended_at: String?
    }

    private struct MemberRow: Decodable {
        let call_id: String
        let user_id: String
        let state: String
        let language: String?
        let invited_at: String?
        let joined_at: String?
    }

    func roster(callId: String) async -> GroupRoster? {
        guard GroupCallsFeature.isEnabled else { return nil }
        do {
            let callResponse = try await client.from("group_calls").select().eq("id", value: callId).limit(1).execute()
            guard let call = (try? JSONDecoder().decode([CallRow].self, from: callResponse.data))?.first else { return nil }
            let membersResponse = try await client.from("group_call_participants").select().eq("call_id", value: callId).execute()
            let rows = (try? JSONDecoder().decode([MemberRow].self, from: membersResponse.data)) ?? []
            let members = rows.compactMap { row -> GroupMember? in
                guard let state = GroupMemberState(rawValue: row.state) else { return nil }
                return GroupMember(userId: row.user_id.lowercased(), state: state, language: row.language,
                                   invitedAt: row.invited_at.flatMap(PostgresDate.parse),
                                   joinedAt: row.joined_at.flatMap(PostgresDate.parse))
            }
            return GroupRoster(callId: call.id, hostId: call.host_id.lowercased(), isVideo: call.kind != "audio",
                               endedAt: call.ended_at.flatMap(PostgresDate.parse), members: members)
        } catch {
            debugLog("[group] roster read failed: \(error)")
            return nil
        }
    }

    // MARK: - Incoming invites (spec §2 "Incoming")

    /// Polls every 1.5 s for fresh invites and calls `onInvite` once per call (on the main queue).
    func startWatchingInvites(onInvite: @escaping @MainActor (GroupRoster) -> Void) {
        guard GroupCallsFeature.isEnabled else { return }
        let task = Task.detached(priority: .utility) { [weak self] in
            while !Task.isCancelled {
                await self?.pollInvites(onInvite: onInvite)
                try? await Task.sleep(nanoseconds: 1_500_000_000)
            }
        }
        withLock {
            incomingTask?.cancel()
            incomingTask = task
        }
    }

    func stopWatchingInvites() {
        withLock {
            incomingTask?.cancel()
            incomingTask = nil
        }
    }

    /// Marks a call as already handled (e.g. it rang through CallKit first).
    func markAnnounced(_ callId: String) {
        _ = withLock { announcedInvites.insert(callId) }
    }

    private struct InviteRow: Decodable { let call_id: String }

    private func pollInvites(onInvite: @escaping @MainActor (GroupRoster) -> Void) async {
        guard let me else { return }
        let cutoff = ISO8601DateFormatter().string(from: Date().addingTimeInterval(-Self.inviteMaxAge))
        do {
            let response = try await client.from("group_call_participants")
                .select("call_id")
                .eq("user_id", value: me)
                .eq("state", value: GroupMemberState.invited.rawValue)
                .gte("invited_at", value: cutoff)
                .limit(5)
                .execute()
            let rows = (try? JSONDecoder().decode([InviteRow].self, from: response.data)) ?? []
            for row in rows {
                let isNew = withLock { announcedInvites.insert(row.call_id).inserted }
                guard isNew else { continue }
                guard let roster = await roster(callId: row.call_id), roster.endedAt == nil else { continue }
                await onInvite(roster)
            }
        } catch {
            debugLog("[group] invite poll failed: \(error)")
        }
    }

    // MARK: - Per-recipient signals (spec §2 "Signals")

    private struct SignalInsert: Encodable {
        let id: String
        let call_id: String
        let from_id: String
        let to_id: String
        let type: String
        let sdp: String?
        let candidate: String?
        let sdp_mline_index: Int32?
        let sdp_mid: String?
    }

    func send(callId: String, to peerId: String, type: GroupSignalType, sdp: String? = nil,
              candidate: String? = nil, sdpMLineIndex: Int32? = nil, sdpMid: String? = nil) async {
        guard GroupCallsFeature.isEnabled, let me else { return }
        let row = SignalInsert(id: UUID().uuidString.uppercased(), call_id: callId, from_id: me, to_id: peerId,
                               type: type.rawValue, sdp: sdp, candidate: candidate,
                               sdp_mline_index: sdpMLineIndex, sdp_mid: sdpMid)
        do {
            _ = try await client.from("group_call_signals").insert(row).execute()
        } catch {
            debugLog("[group] signal send failed (\(type.rawValue)): \(error)")
        }
    }

    private struct SignalRow: Decodable {
        let id: String
        let call_id: String
        let from_id: String
        let to_id: String
        let type: String
        let sdp: String?
        let candidate: String?
        let sdp_mline_index: Int32?
        let sdp_mid: String?
    }

    /// Polls every 0.5 s for signals addressed to me; each id is delivered once, offers/answers
    /// before ICE candidates in the same batch. Returns the task so the caller can cancel it.
    func watchSignals(callId: String, onSignal: @escaping @MainActor (GroupSignal) -> Void) -> Task<Void, Never>? {
        guard GroupCallsFeature.isEnabled else { return nil }
        let client = self.client
        return Task.detached(priority: .userInitiated) { [weak self] in
            var seen = Set<String>()
            while !Task.isCancelled {
                if let me = self?.me {
                    do {
                        let response = try await client.from("group_call_signals")
                            .select()
                            .eq("call_id", value: callId)
                            .eq("to_id", value: me)
                            .order("created_at", ascending: true)
                            .limit(500)
                            .execute()
                        let rows = (try? JSONDecoder().decode([SignalRow].self, from: response.data)) ?? []
                        var fresh: [GroupSignal] = []
                        for row in rows where !seen.contains(row.id) {
                            seen.insert(row.id)
                            guard let type = GroupSignalType(rawValue: row.type) else { continue }
                            fresh.append(GroupSignal(id: row.id, callId: row.call_id, fromId: row.from_id.lowercased(),
                                                     toId: row.to_id.lowercased(), type: type, sdp: row.sdp,
                                                     candidate: row.candidate, sdpMLineIndex: row.sdp_mline_index,
                                                     sdpMid: row.sdp_mid))
                        }
                        let ordered = fresh.filter { $0.type != .iceCandidate } + fresh.filter { $0.type == .iceCandidate }
                        for signal in ordered where !Task.isCancelled {
                            await onSignal(signal)
                        }
                    } catch {
                        debugLog("[group] signal poll failed: \(error)")
                    }
                }
                try? await Task.sleep(nanoseconds: 500_000_000)
            }
        }
    }

    // MARK: - Helpers

    /// A Postgres `text` result arrives as a JSON string ("\"ABC\"").
    private static func decodeText(_ data: Data) -> String? {
        if let value = try? JSONDecoder().decode(String.self, from: data) { return value }
        guard let raw = String(data: data, encoding: .utf8) else { return nil }
        let trimmed = raw.trimmingCharacters(in: CharacterSet(charactersIn: "\" \n\r\t"))
        return trimmed.isEmpty ? nil : trimmed
    }
}
