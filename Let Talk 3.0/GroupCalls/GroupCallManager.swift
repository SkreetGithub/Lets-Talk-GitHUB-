import Foundation
import WebRTC
import AVFoundation
import UIKit

// MARK: - Group call engine (docs/GROUP_CALLS_SPEC.md §2, §3, §7)
//
// Up to 4 people, mesh WebRTC: one RTCPeerConnection per other person (at most 3).
// Completely separate from the 1-on-1 engine (WebRTCCallManager): its own peer connection
// factory (created only when a group call starts), its own signaling tables, its own state.
// The two never run at the same time: a group call refuses to start while a 1-on-1 call is
// busy, and "Add person" ends the 1-on-1 call before group media starts.
//
// Threading: everything here runs on the main actor. WebRTC delegate callbacks arrive on
// WebRTC's threads in `GroupPeerLink` and hop to the main actor before touching state.

@MainActor
final class GroupCallManager: ObservableObject {
    static let shared = GroupCallManager()

    enum Status: Equatable { case idle, incoming, joining, active, ended }
    enum LinkStatus: Equatable { case connecting, connected, reconnecting, failed }

    struct PeerView: Identifiable, Equatable {
        let userId: String
        var status: LinkStatus = .connecting
        var videoOn = false
        var level: Double = 0
        var id: String { userId }
    }

    // MARK: Published state (read by the UI)

    @Published private(set) var status: Status = .idle
    @Published private(set) var callId: String?
    @Published private(set) var isVideoCall = true
    @Published private(set) var hostId: String?
    @Published private(set) var members: [GroupMember] = []
    @Published private(set) var peers: [String: PeerView] = [:]
    @Published private(set) var isMuted = false
    @Published private(set) var isCameraOn = false
    @Published private(set) var isAudioOnly = false
    @Published private(set) var isAutoAudioOnly = false
    @Published private(set) var isSpeakerOn = true
    @Published private(set) var activeSpeaker: String?
    @Published private(set) var names: [String: String] = [:]
    /// A short message for the call screen ("Everyone left", "Video paused to keep audio clear").
    @Published var notice: String?

    var isBusy: Bool { status != .idle && status != .ended }
    var me: String { AuthManager.shared.currentUserId?.lowercased() ?? "" }
    var isSendingVideo: Bool { isCameraOn && !isAudioOnly && !isAutoAudioOnly && localVideoTrack != nil }
    /// Everyone in the call or still being rung (me included), for the "max 4" check in the UI.
    var activeCount: Int { members.filter { [GroupMemberState.invited, .ringing, .joined].contains($0.state) }.count }

    /// Set by "Add person": when the group link to this 1-on-1 partner connects, the 1-on-1 call ends.
    var pendingUpgradePeer: String?

    // MARK: Private

    private let signaling = GroupSignalingService.shared
    private var links: [String: GroupPeerLink] = [:]
    private var signalTask: Task<Void, Never>?
    private var rosterTask: Task<Void, Never>?
    private var ringTask: Task<Void, Never>?
    private var statsTask: Task<Void, Never>?
    private var joinedAt = Date.distantPast
    private var configuration: RTCConfiguration?
    private var lowBandwidthSince: Date?
    private var goodBandwidthSince: Date?
    private var loudSamples: [String: Int] = [:]
    private var lastAppliedSmall: Bool?

    private var localAudioTrack: RTCAudioTrack?
    private var localVideoTrack: RTCVideoTrack?
    private var videoSource: RTCVideoSource?
    private var capturer: RTCCameraVideoCapturer?
    private var usingFrontCamera = true
    private weak var localRenderer: RTCMTLVideoView?
    private var remoteRenderers: [String: RTCMTLVideoView] = [:]

    /// Created the first time a group call needs it, never at launch (flag off = never created).
    private lazy var factory: RTCPeerConnectionFactory = {
        RTCInitializeSSL()
        return RTCPeerConnectionFactory(encoderFactory: RTCDefaultVideoEncoderFactory(),
                                        decoderFactory: RTCDefaultVideoDecoderFactory())
    }()

    private static let ringSeconds: UInt64 = 45
    private static let giveUpSeconds: UInt64 = 20

    private init() {}

    // MARK: - Names

    func name(for userId: String) -> String {
        if userId == me { return L("group.you") }
        if let known = names[userId], !known.isEmpty { return known }
        return L("group.someone")
    }

    func loadNames(_ ids: [String]) {
        for id in ids where id != me && names[id] == nil {
            names[id] = ""   // mark as loading so it's fetched once
            Task { [weak self] in
                let user = try? await DatabaseManager.shared.getUser(id: id)
                guard let self else { return }
                // On failure keep "" (shown as "Someone") so it isn't fetched again every poll.
                if let name = user?.name, !name.isEmpty { self.names[id] = name }
            }
        }
    }

    // MARK: - Start / ring / join

    /// New group call (Contacts › New group call, or "Add person" with fromCallId = the 1-on-1 call).
    @discardableResult
    func startNewCall(invitees: [String], isVideo: Bool, fromCallId: String? = nil) async throws -> String {
        guard GroupCallsFeature.isEnabled else { throw GroupCallError.disabled }
        guard !isBusy else { throw GroupCallError.busy }
        guard !invitees.isEmpty, invitees.count <= GroupCallsFeature.maxPeople - 1 else { throw GroupCallError.noInvitees }
        reset()
        status = .joining
        isVideoCall = isVideo
        hostId = me
        do {
            prepareMedia(video: isVideo)
            let id = try await signaling.createCall(invitees: invitees, isVideo: isVideo, fromCallId: fromCallId,
                                                    language: GroupTranslationSession.shared.myLanguage.code)
            callId = id
            signaling.markAnnounced(id)
            Task { await GroupSignalingService.shared.ring(callId: id) }
            await enter(callId: id, asNewcomer: false)
            return id
        } catch {
            let friendly = GroupCallError.from(error)
            finish(notice: friendly.localizedDescription)
            throw friendly
        }
    }

    /// An invite found by the in-app poll — show the incoming screen.
    func handleInvite(_ roster: GroupRoster) {
        guard GroupCallsFeature.isEnabled, !isBusy, !WebRTCCallManager.shared.isBusy else { return }
        guard SettingsManager.shared.settings.privacy.allowCalls else {
            Task { try? await GroupSignalingService.shared.setState(callId: roster.callId, state: .declined) }
            return
        }
        reset()
        status = .incoming
        callId = roster.callId
        hostId = roster.hostId
        isVideoCall = roster.isVideo
        members = roster.members
        loadNames(roster.members.map(\.userId))
        Task { try? await GroupSignalingService.shared.setState(callId: roster.callId, state: .ringing) }

        // Keep the member list fresh while ringing; stop if the call ends.
        let id = roster.callId
        rosterTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_500_000_000)
                guard let fresh = await GroupSignalingService.shared.roster(callId: id) else { continue }
                guard let self, self.status == .incoming, self.callId == id else { return }
                self.members = fresh.members
                self.loadNames(fresh.members.map(\.userId))
                if fresh.endedAt != nil { self.finish(notice: nil); return }
            }
        }
        ringTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: Self.ringSeconds * 1_000_000_000)
            guard !Task.isCancelled, let self, self.status == .incoming, self.callId == id else { return }
            try? await GroupSignalingService.shared.setState(callId: id, state: .missed)
            self.finish(notice: nil)
        }
    }

    func accept(isVideo: Bool) async {
        guard status == .incoming, let id = callId else { return }
        await joinExisting(callId: id, isVideo: isVideo)
    }

    /// Join without ringing: after Accept, from CallKit, or when my 1-on-1 partner sent
    /// {"type":"group"} (spec §6). As the newest joiner I offer to everyone already joined.
    func joinExisting(callId id: String, isVideo: Bool) async {
        guard GroupCallsFeature.isEnabled else { return }
        if isBusy && status != .incoming { return }
        ringTask?.cancel()
        rosterTask?.cancel()
        if status != .incoming { reset() }
        status = .joining
        callId = id
        isVideoCall = isVideo
        signaling.markAnnounced(id)
        do {
            prepareMedia(video: isVideo)
            try await signaling.setState(callId: id, state: .joined, language: GroupTranslationSession.shared.myLanguage.code)
            await enter(callId: id, asNewcomer: true)
        } catch {
            finish(notice: GroupCallError.from(error).localizedDescription)
        }
    }

    /// "Add person" (adder side): the group call already exists with me as joined host; start
    /// media and signaling now that the 1-on-1 call has ended.
    func resumeHostedCall(callId id: String, isVideo: Bool) async {
        guard GroupCallsFeature.isEnabled, !isBusy else { return }
        reset()
        status = .joining
        callId = id
        hostId = me
        isVideoCall = isVideo
        signaling.markAnnounced(id)
        prepareMedia(video: isVideo)
        await enter(callId: id, asNewcomer: false)
    }

    func decline() async {
        if let id = callId {
            try? await signaling.setState(callId: id, state: .declined)
        }
        finish(notice: nil)
    }

    func leave() async {
        guard let id = callId, isBusy else { return }
        for peerId in links.keys {
            await signaling.send(callId: id, to: peerId, type: .bye)
        }
        try? await signaling.setState(callId: id, state: .left)
        finish(notice: notice)
    }

    /// Adds one person (any joined participant can). Throws GroupCallError for the UI.
    func invite(userId: String) async throws {
        guard let id = callId, status == .active else { throw GroupCallError.ended }
        guard activeCount < GroupCallsFeature.maxPeople else { throw GroupCallError.full }
        try await signaling.invite(callId: id, userId: userId)
        Task { await GroupSignalingService.shared.ring(callId: id) }
    }

    // MARK: - Entering the call

    private func enter(callId id: String, asNewcomer: Bool) async {
        joinedAt = Date()
        let speaker = isVideoCall || SettingsManager.shared.settings.audio.speakerMode
        configureAudioSession(speaker: speaker)
        isSpeakerOn = speaker
        configuration = await STUNTurnConfiguration.shared.makeConfiguration()
        guard self.callId == id, status == .joining else { return }   // left while connecting

        signalTask = signaling.watchSignals(callId: id) { [weak self] signal in
            self?.receive(signal)
        }
        let roster = await signaling.roster(callId: id)
        guard self.callId == id, status == .joining else { return }
        status = .active
        if let roster {
            hostId = roster.hostId
            isVideoCall = roster.isVideo
            members = roster.members
            loadNames(roster.members.map(\.userId))
            if asNewcomer {
                for member in roster.members where member.state == .joined && member.userId != me {
                    offer(to: member.userId, iceRestart: false)
                }
            }
        }
        rosterTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_500_000_000)
                guard let fresh = await GroupSignalingService.shared.roster(callId: id) else { continue }
                self?.onRoster(fresh)
            }
        }
        statsTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 400_000_000)
                await self?.sampleStats()
            }
        }
        GroupTranslationSession.shared.callDidStart()
    }

    private func onRoster(_ roster: GroupRoster) {
        guard status == .active, roster.callId == callId else { return }
        members = roster.members
        loadNames(roster.members.map(\.userId))
        if roster.endedAt != nil {
            finish(notice: L("group.everyoneLeft"))
            return
        }
        let joined = Set(roster.members.filter { $0.state == .joined }.map(\.userId))
        for (peerId, link) in links where !joined.contains(peerId) {
            // A link younger than 5 s may come from an offer that raced a stale roster read.
            if Date().timeIntervalSince(link.createdAt) > 5 { dropLink(peerId) }
        }
        // Someone who joined before me but whose link never formed (lost signal): offer.
        for member in roster.members where member.state == .joined && member.userId != me && links[member.userId] == nil {
            let theyFirst = (member.joinedAt ?? .distantFuture) < joinedAt
            if theyFirst && Date().timeIntervalSince(joinedAt) > 3 {
                offer(to: member.userId, iceRestart: false)
            }
        }
        let others = roster.members.filter { $0.userId != me && [GroupMemberState.joined, .invited, .ringing].contains($0.state) }
        if others.isEmpty && Date().timeIntervalSince(joinedAt) > 5 {
            notice = L("group.everyoneLeft")
            Task { [weak self] in await self?.leave() }
        }
    }

    // MARK: - Peer links

    private func makeLink(_ peerId: String, iOffered: Bool) -> GroupPeerLink? {
        guard let configuration else { return nil }
        let link = GroupPeerLink(peerId: peerId, iOffered: iOffered, manager: self)
        let constraints = RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil)
        guard let pc = factory.peerConnection(with: configuration, constraints: constraints, delegate: link) else { return nil }
        link.pc = pc
        // Same shape as 1-on-1: audio m-line first, then an always-present video m-line.
        if let audio = localAudioTrack { pc.add(audio, streamIds: ["stream0"]) }
        if let video = localVideoTrack { pc.add(video, streamIds: ["stream0"]) }
        links[peerId] = link
        var view = peers[peerId] ?? PeerView(userId: peerId)
        view.status = .connecting
        peers[peerId] = view
        applySendState(link)

        // Give up on a link that never connects (spec §3: 20 s).
        Task { [weak self, weak link] in
            try? await Task.sleep(nanoseconds: Self.giveUpSeconds * 1_000_000_000)
            guard let self, let link, self.links[peerId] === link else { return }
            if self.peers[peerId]?.status != .connected {
                self.setPeer(peerId) { $0.status = .failed }
            }
        }
        return link
    }

    private func offer(to peerId: String, iceRestart: Bool) {
        guard let id = callId else { return }
        var found = links[peerId]
        if found == nil {
            found = makeLink(peerId, iOffered: true)
            if let created = found, let pc = created.pc {
                let config = RTCDataChannelConfiguration()
                config.isOrdered = true
                if let channel = pc.dataChannel(forLabel: "group", configuration: config) {
                    channel.delegate = created
                    created.channel = channel
                }
            }
        }
        guard let link = found, let pc = link.pc else {
            setPeer(peerId) { $0.status = .failed }
            return
        }
        link.makingOffer = true
        var mandatory = [kRTCMediaConstraintsOfferToReceiveAudio: kRTCMediaConstraintsValueTrue,
                         kRTCMediaConstraintsOfferToReceiveVideo: kRTCMediaConstraintsValueTrue]
        if iceRestart { mandatory[kRTCMediaConstraintsIceRestart] = kRTCMediaConstraintsValueTrue }
        let constraints = RTCMediaConstraints(mandatoryConstraints: mandatory, optionalConstraints: nil)
        Task { [weak self] in
            defer { link.makingOffer = false }
            do {
                let sdp = try await GroupRTC.offer(pc, constraints: constraints)
                try await GroupRTC.setLocal(pc, sdp)
                await GroupSignalingService.shared.send(callId: id, to: peerId, type: .offer, sdp: sdp.sdp)
            } catch {
                debugLog("[group] offer to \(peerId) failed: \(error)")
                self?.setPeer(peerId) { $0.status = .failed }
            }
        }
    }

    private func receive(_ signal: GroupSignal) {
        guard signal.toId == me, signal.callId == callId, status == .active || status == .joining else { return }
        let peerId = signal.fromId
        guard peerId != me else { return }
        switch signal.type {
        case .bye:
            dropLink(peerId)
        case .offer:
            guard let sdp = signal.sdp else { return }
            handleOffer(from: peerId, sdp: sdp)
        case .answer:
            guard let sdp = signal.sdp, let link = links[peerId], let pc = link.pc,
                  pc.signalingState == .haveLocalOffer else { return }
            Task { [weak self] in
                do {
                    try await GroupRTC.setRemote(pc, RTCSessionDescription(type: .answer, sdp: sdp))
                    self?.flushCandidates(link)
                } catch {
                    debugLog("[group] answer from \(peerId) failed: \(error)")
                    self?.setPeer(peerId) { $0.status = .failed }
                }
            }
        case .iceCandidate:
            guard let candidate = signal.candidate else { return }
            let mid: String? = (signal.sdpMid?.isEmpty ?? true) ? nil : signal.sdpMid
            let ice = RTCIceCandidate(sdp: candidate, sdpMLineIndex: signal.sdpMLineIndex ?? 0, sdpMid: mid)
            guard let link = links[peerId] ?? makeLink(peerId, iOffered: false) else { return }
            if link.hasRemote, let pc = link.pc {
                pc.add(ice) { error in
                    if let error { debugLog("[group] add candidate failed: \(error)") }
                }
            } else {
                link.pending.append(ice)
            }
        }
    }

    /// Spec §3 glare rule: the larger user id is "polite" and rolls back its own offer;
    /// the smaller ("impolite") one ignores the colliding offer.
    private func handleOffer(from peerId: String, sdp: String) {
        guard let id = callId else { return }
        var found = links[peerId]
        var rollback = false
        if let existing = found, let pc = existing.pc {
            let collision = existing.makingOffer || pc.signalingState != .stable
            let polite = me > peerId
            if collision && !polite { return }
            rollback = collision
        }
        if found == nil { found = makeLink(peerId, iOffered: false) }
        guard let link = found, let pc = link.pc else { return }
        Task { [weak self] in
            do {
                if rollback {
                    do {
                        try await GroupRTC.setLocal(pc, RTCSessionDescription(type: .rollback, sdp: ""))
                    } catch {
                        // No rollback on this connection: start the link again and answer on the new one.
                        guard let self else { return }
                        self.dropLink(peerId)
                        self.handleOffer(from: peerId, sdp: sdp)
                        return
                    }
                    link.iOffered = false
                }
                try await GroupRTC.setRemote(pc, RTCSessionDescription(type: .offer, sdp: sdp))
                self?.flushCandidates(link)
                let answer = try await GroupRTC.answer(pc)
                try await GroupRTC.setLocal(pc, answer)
                await GroupSignalingService.shared.send(callId: id, to: peerId, type: .answer, sdp: answer.sdp)
                self?.applySendState(link)
                self?.applyQuality(force: true)
            } catch {
                debugLog("[group] answering \(peerId) failed: \(error)")
                self?.setPeer(peerId) { $0.status = .failed }
            }
        }
    }

    private func flushCandidates(_ link: GroupPeerLink) {
        link.hasRemote = true
        guard let pc = link.pc else { return }
        let queued = link.pending
        link.pending.removeAll()
        for candidate in queued {
            pc.add(candidate) { _ in }
        }
    }

    private func dropLink(_ peerId: String) {
        guard let link = links.removeValue(forKey: peerId) else { return }
        link.disconnectTask?.cancel()
        link.channel?.delegate = nil
        link.channel?.close()
        if let renderer = remoteRenderers[peerId] { link.remoteVideoTrack?.remove(renderer) }
        link.pc?.close()
        link.pc = nil
        peers[peerId] = nil
        loudSamples[peerId] = nil
        if activeSpeaker == peerId { activeSpeaker = nil }
        GroupTranslationSession.shared.peerLeft(peerId)
        applyQuality(force: false)
    }

    private func setPeer(_ peerId: String, _ change: (inout PeerView) -> Void) {
        guard links[peerId] != nil || peers[peerId] != nil else { return }
        var view = peers[peerId] ?? PeerView(userId: peerId)
        change(&view)
        peers[peerId] = view
    }

    // MARK: - Callbacks from GroupPeerLink (already on the main actor)

    func linkIceChanged(_ link: GroupPeerLink, _ state: RTCIceConnectionState) {
        guard links[link.peerId] === link else { return }
        switch state {
        case .connected, .completed:
            link.disconnectTask?.cancel()
            link.restarts = 0
            setPeer(link.peerId) { $0.status = .connected }
            applyQuality(force: true)
            if link.peerId == pendingUpgradePeer {
                pendingUpgradePeer = nil
                if WebRTCCallManager.shared.isBusy {
                    Task { await WebRTCCallManager.shared.endCall() }
                }
            }
        case .disconnected:
            setPeer(link.peerId) { $0.status = .reconnecting }
            link.disconnectTask?.cancel()
            link.disconnectTask = Task { [weak self, weak link] in
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                guard !Task.isCancelled, let self, let link else { return }
                self.restart(link)
            }
        case .failed:
            restart(link)
        default:
            break
        }
    }

    /// Spec §3: the side that offered the link restarts ICE, at most twice, 5 s apart.
    private func restart(_ link: GroupPeerLink) {
        guard links[link.peerId] === link else { return }
        guard link.restarts < 2 else {
            setPeer(link.peerId) { $0.status = .failed }
            return
        }
        link.restarts += 1
        setPeer(link.peerId) { $0.status = .reconnecting }
        if link.iOffered { offer(to: link.peerId, iceRestart: true) }
    }

    func linkGeneratedCandidate(_ link: GroupPeerLink, _ candidate: RTCIceCandidate) {
        guard links[link.peerId] === link, let id = callId else { return }
        let peerId = link.peerId
        let sdp = candidate.sdp
        let index = candidate.sdpMLineIndex
        let mid = candidate.sdpMid ?? ""
        Task {
            await GroupSignalingService.shared.send(callId: id, to: peerId, type: .iceCandidate,
                                                    candidate: sdp, sdpMLineIndex: index, sdpMid: mid)
        }
    }

    func linkReceivedTrack(_ link: GroupPeerLink, _ track: RTCMediaStreamTrack) {
        guard links[link.peerId] === link else { return }
        if let video = track as? RTCVideoTrack {
            guard link.remoteVideoTrack !== video else { return }
            if let renderer = remoteRenderers[link.peerId] {
                link.remoteVideoTrack?.remove(renderer)
                video.add(renderer)
            }
            link.remoteVideoTrack = video
        } else if let audio = track as? RTCAudioTrack {
            link.remoteAudioTrack = audio
        }
    }

    func linkOpenedChannel(_ link: GroupPeerLink, _ channel: RTCDataChannel) {
        guard links[link.peerId] === link else { return }
        link.channel = channel
        if channel.readyState == .open { linkChannelOpened(link) }
    }

    func linkChannelOpened(_ link: GroupPeerLink) {
        guard links[link.peerId] === link else { return }
        sendVideoState(to: link.peerId)
        GroupTranslationSession.shared.channelOpened(link.peerId)
    }

    func linkReceivedData(_ link: GroupPeerLink, _ data: Data) {
        guard links[link.peerId] === link else { return }
        if let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
           let type = object["type"] as? String {
            if type == "video" {
                let on = (object["on"] as? String) == "1"
                setPeer(link.peerId) { $0.videoOn = on }
                return
            }
            if type == "speaking" {
                if (object["on"] as? String) == "1" { activeSpeaker = link.peerId }
                return
            }
        }
        GroupTranslationSession.shared.handle(from: link.peerId, data: data)
    }

    // MARK: - Data channel

    func send(_ data: Data, to peerId: String) {
        guard let channel = links[peerId]?.channel, channel.readyState == .open else { return }
        channel.sendData(RTCDataBuffer(data: data, isBinary: false))
    }

    func broadcast(_ data: Data) {
        for peerId in links.keys { send(data, to: peerId) }
    }

    private func sendVideoState(to peerId: String? = nil) {
        let packet = ["type": "video", "on": isSendingVideo ? "1" : "0"]
        guard let data = try? JSONSerialization.data(withJSONObject: packet) else { return }
        if let peerId { send(data, to: peerId) } else { broadcast(data) }
    }

    /// Ducks one speaker's real voice while their translation plays (spec §5).
    func setPeerVolume(_ peerId: String, _ volume: Double) {
        links[peerId]?.remoteAudioTrack?.source.volume = max(0, min(10, volume))
    }

    // MARK: - Media

    private func prepareMedia(video: Bool) {
        guard localAudioTrack == nil else { return }
        let audioSource = factory.audioSource(with: nil)
        localAudioTrack = factory.audioTrack(with: audioSource, trackId: "group-audio0")
        let source = factory.videoSource()
        videoSource = source
        capturer = RTCCameraVideoCapturer(delegate: source)
        let track = factory.videoTrack(with: source, trackId: "group-video0")
        track.isEnabled = video
        localVideoTrack = track
        isCameraOn = video
        if let renderer = localRenderer { track.add(renderer) }
        if video { startCapture() }   // no-op on the Simulator (no camera)
    }

    private func startCapture() {
        guard let capturer,
              let device = cameraDevice(usingFrontCamera ? .front : .back) ?? cameraDevice(.back),
              let format = bestFormat(for: device) else { return }
        capturer.startCapture(with: device, format: format, fps: 30)
    }

    private func cameraDevice(_ position: AVCaptureDevice.Position) -> AVCaptureDevice? {
        RTCCameraVideoCapturer.captureDevices().first { $0.position == position }
    }

    /// A 720p-ish 30 fps format (scaled to 360p/15 fps for 3–4 people, see applyQuality).
    private func bestFormat(for device: AVCaptureDevice) -> AVCaptureDevice.Format? {
        let formats = RTCCameraVideoCapturer.supportedFormats(for: device)
        let target: Int32 = 1280
        return formats
            .filter { format in format.videoSupportedFrameRateRanges.contains { $0.maxFrameRate >= 30 } }
            .min { a, b in
                abs(CMVideoFormatDescriptionGetDimensions(a.formatDescription).width - target)
                    < abs(CMVideoFormatDescriptionGetDimensions(b.formatDescription).width - target)
            } ?? formats.last
    }

    func setMuted(_ muted: Bool) {
        isMuted = muted
        localAudioTrack?.isEnabled = !muted
        GroupTranslationSession.shared.setMuted(muted)
    }

    func setCamera(_ on: Bool) {
        isCameraOn = on
        localVideoTrack?.isEnabled = on
        if on {
            startCapture()
            if !isSpeakerOn { setSpeaker(true) }
        } else {
            capturer?.stopCapture()
        }
        pushVideoTrack()
    }

    /// Manual "Audio only" (spec §7).
    func setAudioOnly(_ on: Bool) {
        isAudioOnly = on
        isAutoAudioOnly = false
        lowBandwidthSince = nil
        goodBandwidthSince = nil
        pushVideoTrack()
    }

    func switchCamera() {
        guard let capturer, isCameraOn else { return }
        usingFrontCamera.toggle()
        guard let device = cameraDevice(usingFrontCamera ? .front : .back),
              let format = bestFormat(for: device) else { return }
        capturer.stopCapture {
            capturer.startCapture(with: device, format: format, fps: 30)
        }
    }

    func setSpeaker(_ on: Bool) {
        isSpeakerOn = on
        let rtcSession = RTCAudioSession.sharedInstance()
        rtcSession.lockForConfiguration()
        defer { rtcSession.unlockForConfiguration() }
        do {
            try rtcSession.session.overrideOutputAudioPort(on ? .speaker : .none)
        } catch {
            debugLog("[group] speaker toggle failed: \(error)")
        }
    }

    /// Puts my camera on every link, or takes it off (track nil) when not sending video.
    private func pushVideoTrack() {
        for link in links.values { applySendState(link) }
        sendVideoState()
        applyQuality(force: true)
    }

    private func applySendState(_ link: GroupPeerLink) {
        guard let pc = link.pc else { return }
        let track: RTCVideoTrack? = isSendingVideo ? localVideoTrack : nil
        for transceiver in pc.transceivers where transceiver.mediaType == .video {
            transceiver.sender.track = track
        }
    }

    /// Spec §7: 2 people → 720p30 up to 1.5 Mbps; 3–4 people → 360p15 up to 500 kbps.
    /// Audio is sent with high network priority, video with low.
    private func applyQuality(force: Bool) {
        let small = links.count + 1 >= 3
        if force || lastAppliedSmall != small {
            lastAppliedSmall = small
            videoSource?.adaptOutputFormat(toWidth: small ? 640 : 1280, height: small ? 360 : 720, fps: small ? 15 : 30)
        }
        for link in links.values {
            guard let pc = link.pc else { continue }
            for transceiver in pc.transceivers {
                let sender = transceiver.sender
                let parameters = sender.parameters
                guard let encoding = parameters.encodings.first else { continue }
                if transceiver.mediaType == .audio {
                    encoding.networkPriority = .high
                    encoding.bitratePriority = 4.0
                } else if transceiver.mediaType == .video {
                    encoding.networkPriority = .low
                    encoding.bitratePriority = 1.0
                    encoding.maxBitrateBps = NSNumber(value: small ? 500_000 : 1_500_000)
                    encoding.maxFramerate = NSNumber(value: small ? 15 : 30)
                } else {
                    continue
                }
                sender.parameters = parameters
            }
        }
    }

    // MARK: - Speaker highlight + audio-only fallback (spec §7, §8)

    private func sampleStats() async {
        var outgoing: Double?
        var bandwidthLimited = false
        for (peerId, link) in links {
            guard let pc = link.pc else { continue }
            let sample = await GroupRTC.stats(pc)
            guard links[peerId] === link else { continue }
            setPeer(peerId) { $0.level = sample.level }
            loudSamples[peerId] = sample.level > 0.04 ? (loudSamples[peerId] ?? 0) + 1 : 0
            if let value = sample.availableOutgoing { outgoing = min(outgoing ?? value, value) }
            if sample.bandwidthLimited { bandwidthLimited = true }
        }
        // Loudest remote speaker held for ≥ 2 samples (~0.8 s).
        let loud = loudSamples.filter { $0.value >= 2 }.map(\.key)
        if let loudest = loud.max(by: { (peers[$0]?.level ?? 0) < (peers[$1]?.level ?? 0) }), activeSpeaker != loudest {
            activeSpeaker = loudest
        }

        let now = Date()
        let low = (outgoing.map { $0 < 300_000 } ?? false) || bandwidthLimited
        let good = outgoing.map { $0 >= 800_000 } ?? false
        if low {
            goodBandwidthSince = nil
            if lowBandwidthSince == nil { lowBandwidthSince = now }
        } else if good {
            lowBandwidthSince = nil
            if goodBandwidthSince == nil { goodBandwidthSince = now }
        }
        if !isAutoAudioOnly, isSendingVideo, let since = lowBandwidthSince, now.timeIntervalSince(since) > 10 {
            isAutoAudioOnly = true
            notice = L("group.videoPaused")
            pushVideoTrack()
        } else if isAutoAudioOnly, let since = goodBandwidthSince, now.timeIntervalSince(since) > 30 {
            isAutoAudioOnly = false
            notice = nil
            pushVideoTrack()
        }
    }

    // MARK: - Video views

    func setLocalRenderer(_ view: RTCMTLVideoView) {
        if let old = localRenderer, old !== view { localVideoTrack?.remove(old) }
        localRenderer = view
        localVideoTrack?.add(view)
    }

    func setRemoteRenderer(_ view: RTCMTLVideoView, for peerId: String) {
        if let old = remoteRenderers[peerId], old !== view { links[peerId]?.remoteVideoTrack?.remove(old) }
        remoteRenderers[peerId] = view
        links[peerId]?.remoteVideoTrack?.add(view)
    }

    // MARK: - Audio session (only active during a call; same setup as 1-on-1)

    private func configureAudioSession(speaker: Bool) {
        let rtcSession = RTCAudioSession.sharedInstance()
        rtcSession.lockForConfiguration()
        defer { rtcSession.unlockForConfiguration() }
        do {
            let session = rtcSession.session
            try session.setCategory(.playAndRecord, mode: .voiceChat, options: [.allowBluetooth, .allowBluetoothA2DP])
            try session.setActive(true)
            try session.overrideOutputAudioPort(speaker ? .speaker : .none)
        } catch {
            debugLog("[group] audio session setup failed: \(error)")
        }
    }

    private func deactivateAudioSession() {
        let rtcSession = RTCAudioSession.sharedInstance()
        rtcSession.lockForConfiguration()
        defer { rtcSession.unlockForConfiguration() }
        try? rtcSession.session.setActive(false, options: .notifyOthersOnDeactivation)
    }

    // MARK: - Teardown

    private func reset() {
        notice = nil
        members = []
        peers = [:]
        activeSpeaker = nil
        isMuted = false
        isAudioOnly = false
        isAutoAudioOnly = false
        lowBandwidthSince = nil
        goodBandwidthSince = nil
        loudSamples = [:]
        lastAppliedSmall = nil
        usingFrontCamera = true
        pendingUpgradePeer = nil
    }

    /// Ends the call locally (after leave/decline, an error, or the call ending on the server).
    func finish(notice message: String?) {
        let endedId = callId
        let hadMedia = localAudioTrack != nil
        ringTask?.cancel(); ringTask = nil
        rosterTask?.cancel(); rosterTask = nil
        signalTask?.cancel(); signalTask = nil
        statsTask?.cancel(); statsTask = nil
        for peerId in Array(links.keys) { dropLink(peerId) }
        capturer?.stopCapture()
        capturer = nil
        if let renderer = localRenderer { localVideoTrack?.remove(renderer) }
        localVideoTrack = nil
        localAudioTrack = nil
        videoSource = nil
        remoteRenderers = [:]
        configuration = nil
        GroupTranslationSession.shared.callDidEnd()
        if hadMedia { deactivateAudioSession() }
        if let endedId { GroupCallPushRouter.shared.reportEnded(groupCallId: endedId) }
        notice = message
        status = .ended
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            guard let self, self.status == .ended else { return }
            self.status = .idle
            self.callId = nil
            self.hostId = nil
            self.members = []
            self.peers = [:]
            self.notice = nil
        }
    }
}

// MARK: - One peer connection (WebRTC delegate; hops to the main actor)

final class GroupPeerLink: NSObject {
    let peerId: String
    let createdAt = Date()
    weak var manager: GroupCallManager?

    // Mutated only on the main actor by GroupCallManager.
    var pc: RTCPeerConnection?
    var channel: RTCDataChannel?
    var iOffered: Bool
    var makingOffer = false
    var hasRemote = false
    var pending: [RTCIceCandidate] = []
    var restarts = 0
    var disconnectTask: Task<Void, Never>?
    var remoteVideoTrack: RTCVideoTrack?
    var remoteAudioTrack: RTCAudioTrack?

    init(peerId: String, iOffered: Bool, manager: GroupCallManager) {
        self.peerId = peerId
        self.iOffered = iOffered
        self.manager = manager
        super.init()
    }
}

extension GroupPeerLink: RTCPeerConnectionDelegate {
    func peerConnection(_ peerConnection: RTCPeerConnection, didChange stateChanged: RTCSignalingState) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didAdd stream: RTCMediaStream) {
        var tracks: [RTCMediaStreamTrack] = []
        tracks.append(contentsOf: stream.videoTracks)
        tracks.append(contentsOf: stream.audioTracks)
        Task { @MainActor [weak self] in
            guard let self, let manager = self.manager else { return }
            for track in tracks { manager.linkReceivedTrack(self, track) }
        }
    }

    /// Unified Plan delivers remote tracks here.
    func peerConnection(_ peerConnection: RTCPeerConnection, didAdd rtpReceiver: RTCRtpReceiver, streams mediaStreams: [RTCMediaStream]) {
        guard let track = rtpReceiver.track else { return }
        Task { @MainActor [weak self] in
            guard let self, let manager = self.manager else { return }
            manager.linkReceivedTrack(self, track)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove stream: RTCMediaStream) {}

    func peerConnectionShouldNegotiate(_ peerConnection: RTCPeerConnection) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceConnectionState) {
        Task { @MainActor [weak self] in
            guard let self, let manager = self.manager else { return }
            manager.linkIceChanged(self, newState)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceGatheringState) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didGenerate candidate: RTCIceCandidate) {
        Task { @MainActor [weak self] in
            guard let self, let manager = self.manager else { return }
            manager.linkGeneratedCandidate(self, candidate)
        }
    }

    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove candidates: [RTCIceCandidate]) {}

    func peerConnection(_ peerConnection: RTCPeerConnection, didOpen dataChannel: RTCDataChannel) {
        // The answering side receives the "group" channel the offerer created.
        dataChannel.delegate = self
        Task { @MainActor [weak self] in
            guard let self, let manager = self.manager else { return }
            manager.linkOpenedChannel(self, dataChannel)
        }
    }
}

extension GroupPeerLink: RTCDataChannelDelegate {
    func dataChannelDidChangeState(_ dataChannel: RTCDataChannel) {
        guard dataChannel.readyState == .open else { return }
        Task { @MainActor [weak self] in
            guard let self, let manager = self.manager else { return }
            if self.channel == nil { self.channel = dataChannel }
            manager.linkChannelOpened(self)
        }
    }

    func dataChannel(_ dataChannel: RTCDataChannel, didReceiveMessageWith buffer: RTCDataBuffer) {
        let data = buffer.data
        Task { @MainActor [weak self] in
            guard let self, let manager = self.manager else { return }
            manager.linkReceivedData(self, data)
        }
    }
}

// MARK: - async wrappers around WebRTC's completion handlers

enum GroupRTC {
    static func offer(_ pc: RTCPeerConnection, constraints: RTCMediaConstraints) async throws -> RTCSessionDescription {
        try await withCheckedThrowingContinuation { continuation in
            pc.offer(for: constraints) { sdp, error in
                if let sdp { continuation.resume(returning: sdp) }
                else { continuation.resume(throwing: error ?? GroupCallError.server("offer")) }
            }
        }
    }

    static func answer(_ pc: RTCPeerConnection) async throws -> RTCSessionDescription {
        let constraints = RTCMediaConstraints(
            mandatoryConstraints: [kRTCMediaConstraintsOfferToReceiveAudio: kRTCMediaConstraintsValueTrue,
                                   kRTCMediaConstraintsOfferToReceiveVideo: kRTCMediaConstraintsValueTrue],
            optionalConstraints: nil)
        return try await withCheckedThrowingContinuation { continuation in
            pc.answer(for: constraints) { sdp, error in
                if let sdp { continuation.resume(returning: sdp) }
                else { continuation.resume(throwing: error ?? GroupCallError.server("answer")) }
            }
        }
    }

    static func setLocal(_ pc: RTCPeerConnection, _ sdp: RTCSessionDescription) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            pc.setLocalDescription(sdp) { error in
                if let error { continuation.resume(throwing: error) } else { continuation.resume() }
            }
        }
    }

    static func setRemote(_ pc: RTCPeerConnection, _ sdp: RTCSessionDescription) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            pc.setRemoteDescription(sdp) { error in
                if let error { continuation.resume(throwing: error) } else { continuation.resume() }
            }
        }
    }

    struct StatsSample {
        var level: Double = 0
        var availableOutgoing: Double?
        var bandwidthLimited = false
    }

    /// Remote audio level, available outgoing bitrate and whether video is bandwidth-limited.
    static func stats(_ pc: RTCPeerConnection) async -> StatsSample {
        await withCheckedContinuation { continuation in
            pc.statistics { report in
                var sample = StatsSample()
                for stat in report.statistics.values {
                    switch stat.type {
                    case "inbound-rtp":
                        if let kind = stat.values["kind"] as? String, kind == "audio",
                           let value = stat.values["audioLevel"] as? NSNumber {
                            sample.level = max(sample.level, value.doubleValue)
                        }
                    case "outbound-rtp":
                        if let kind = stat.values["kind"] as? String, kind == "video",
                           let reason = stat.values["qualityLimitationReason"] as? String, reason == "bandwidth" {
                            sample.bandwidthLimited = true
                        }
                    case "candidate-pair":
                        if let nominated = stat.values["nominated"] as? NSNumber, nominated.boolValue,
                           let bitrate = stat.values["availableOutgoingBitrate"] as? NSNumber {
                            sample.availableOutgoing = min(sample.availableOutgoing ?? bitrate.doubleValue, bitrate.doubleValue)
                        }
                    default:
                        break
                    }
                }
                continuation.resume(returning: sample)
            }
        }
    }
}
