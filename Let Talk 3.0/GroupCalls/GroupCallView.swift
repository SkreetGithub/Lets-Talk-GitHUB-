import SwiftUI
import WebRTC

// MARK: - Group call screen (docs/GROUP_CALLS_SPEC.md §8)
//
// Grid: 1 tile = full screen, 2 = split, 3–4 = 2×2 (my own preview is a tile too).
// Yellow ring on the active speaker; per tile: name, muted / camera-off icons and that
// person's translated subtitle line. Controls: mute, camera, audio only, speaker, translation,
// Add person (max 4), leave. Incoming screen: host + other participants, Accept video / voice,
// Decline.

struct GroupCallView: View {
    @ObservedObject private var manager = GroupCallManager.shared
    @ObservedObject private var translation = GroupTranslationSession.shared
    @ObservedObject private var consent = AIConsent.shared
    @State private var showPicker = false
    @State private var inviteError: String?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if manager.status == .incoming {
                GroupIncomingView(manager: manager)
            } else {
                activeCall
            }
        }
        .preferredColorScheme(.dark)
        .sheet(isPresented: $showPicker) {
            GroupPeoplePicker(
                title: L("group.addPerson"),
                limit: max(1, GroupCallsFeature.maxPeople - manager.activeCount),
                excluded: Set(manager.members.filter { [GroupMemberState.invited, .ringing, .joined].contains($0.state) }.map(\.userId)),
                showsKindChoice: false
            ) { ids, _ in
                for id in ids {
                    do {
                        try await manager.invite(userId: id)
                    } catch {
                        inviteError = GroupCallError.from(error).localizedDescription
                    }
                }
            }
        }
        .sheet(isPresented: $consent.needsPrompt) {
            AIConsentView()
        }
        .onChange(of: consent.hasConsented) { _, granted in
            if granted && manager.status == .active { translation.start() }
        }
        .alert(L("group.title"), isPresented: Binding(get: { inviteError != nil }, set: { if !$0 { inviteError = nil } })) {
            Button(L("group.ok"), role: .cancel) { inviteError = nil }
        } message: {
            Text(inviteError ?? "")
        }
    }

    // MARK: Active call

    private var activeCall: some View {
        VStack(spacing: 0) {
            header
            GroupTileGrid(manager: manager, translation: translation)
                .padding(.horizontal, 8)
            if let notice = manager.notice {
                Text(notice)
                    .font(.footnote.weight(.semibold))
                    .foregroundColor(.white)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(Color.white.opacity(0.18), in: Capsule())
                    .padding(.top, 8)
                    .accessibilityAddTraits(.updatesFrequently)
            }
            if let error = translation.errorMessage {
                Text(error).font(.caption).foregroundColor(.orange).padding(.top, 4)
            }
            if !translation.mySpeech.isEmpty {
                Text(String(format: L("group.youSaid"), translation.mySpeech))
                    .font(.caption)
                    .foregroundColor(.white.opacity(0.75))
                    .lineLimit(2)
                    .padding(.horizontal, 20)
                    .padding(.top, 4)
            }
            controls
        }
    }

    private var header: some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(L("group.title"))
                    .font(.headline)
                    .foregroundColor(.white)
                Text(statusLine)
                    .font(.subheadline)
                    .foregroundColor(.white.opacity(0.75))
            }
            Spacer()
            GroupTranslationChip(translation: translation)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }

    private var statusLine: String {
        switch manager.status {
        case .joining: return L("group.connecting")
        case .ended: return L("group.ended")
        default:
            let joined = manager.members.filter { $0.state == .joined }.count
            return String(format: L("group.peopleCount"), max(joined, 1))
        }
    }

    private var controls: some View {
        VStack(spacing: 14) {
            HStack(spacing: 0) {
                GroupControlButton(icon: manager.isMuted ? "mic.slash.fill" : "mic.fill",
                                   label: manager.isMuted ? L("group.unmute") : L("group.mute"),
                                   isOn: manager.isMuted, tint: .red) {
                    manager.setMuted(!manager.isMuted)
                }
                GroupControlButton(icon: manager.isCameraOn ? "video.fill" : "video.slash.fill",
                                   label: manager.isCameraOn ? L("group.cameraOff") : L("group.cameraOn"),
                                   isOn: manager.isCameraOn, tint: .blue) {
                    manager.setCamera(!manager.isCameraOn)
                }
                GroupControlButton(icon: "waveform",
                                   label: L("group.audioOnly"),
                                   isOn: manager.isAudioOnly || manager.isAutoAudioOnly, tint: .orange) {
                    manager.setAudioOnly(!manager.isAudioOnly)
                }
                GroupControlButton(icon: manager.isSpeakerOn ? "speaker.wave.3.fill" : "speaker.fill",
                                   label: L("group.speaker"),
                                   isOn: manager.isSpeakerOn, tint: .blue) {
                    manager.setSpeaker(!manager.isSpeakerOn)
                }
                if manager.isCameraOn {
                    GroupControlButton(icon: "camera.rotate.fill", label: L("group.switchCamera"),
                                       isOn: false, tint: .blue) {
                        manager.switchCamera()
                    }
                }
            }
            HStack(spacing: 40) {
                if manager.status == .active && manager.activeCount < GroupCallsFeature.maxPeople {
                    GroupControlButton(icon: "person.badge.plus", label: L("group.addPerson"),
                                       isOn: false, tint: .green) {
                        showPicker = true
                    }
                }
                Button {
                    Haptics.tap()
                    Task { await manager.leave() }
                } label: {
                    Image(systemName: "phone.down.fill")
                        .font(.system(size: 28, weight: .semibold))
                        .foregroundColor(.white)
                        .frame(width: 72, height: 72)
                        .background(Circle().fill(Color.red))
                }
                .accessibilityLabel(L("group.leave"))
            }
        }
        .padding(.horizontal, 12)
        .padding(.top, 12)
        .padding(.bottom, 24)
    }
}

// MARK: - Grid

private struct GroupTileGrid: View {
    @ObservedObject var manager: GroupCallManager
    @ObservedObject var translation: GroupTranslationSession

    /// Me first, then everyone else in a stable order.
    private var tileIds: [String] {
        let others = manager.peers.keys.sorted { manager.name(for: $0) < manager.name(for: $1) }
        return [manager.me] + others
    }

    var body: some View {
        GeometryReader { geometry in
            let ids = tileIds
            let spacing: CGFloat = 8
            let columns = ids.count >= 3 ? 2 : 1
            let rows = Int((Double(ids.count) / Double(columns)).rounded(.up))
            let width = (geometry.size.width - spacing * CGFloat(columns - 1)) / CGFloat(columns)
            let height = (geometry.size.height - spacing * CGFloat(max(rows - 1, 0))) / CGFloat(max(rows, 1))
            VStack(spacing: spacing) {
                ForEach(0..<rows, id: \.self) { row in
                    HStack(spacing: spacing) {
                        ForEach(0..<columns, id: \.self) { column in
                            let index = row * columns + column
                            if index < ids.count {
                                GroupTile(userId: ids[index], manager: manager, translation: translation)
                                    .frame(width: width, height: height)
                            } else {
                                Color.clear.frame(width: width, height: height)
                            }
                        }
                    }
                }
            }
        }
    }
}

private struct GroupTile: View {
    let userId: String
    @ObservedObject var manager: GroupCallManager
    @ObservedObject var translation: GroupTranslationSession

    private var isMe: Bool { userId == manager.me }
    private var peer: GroupCallManager.PeerView? { manager.peers[userId] }
    private var showsVideo: Bool { isMe ? manager.isSendingVideo : (peer?.videoOn ?? false) && peer?.status == .connected }
    private var isSpeaking: Bool { !isMe && manager.activeSpeaker == userId }
    private var name: String { manager.name(for: userId) }

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(Color(white: 0.16))
            if showsVideo {
                if isMe {
                    GroupLocalVideo()
                } else {
                    GroupRemoteVideo(peerId: userId)
                }
            } else {
                initialsCircle
            }
            VStack {
                Spacer()
                if let line = translation.lines[userId] {
                    Text(String(format: L("group.subtitleLine"), name, line.text))
                        .font(.callout.weight(.semibold))
                        .foregroundColor(.white)
                        .multilineTextAlignment(.center)
                        .lineLimit(3)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .environment(\.colorScheme, .dark)
                        .padding(.horizontal, 6)
                        .accessibilityLabel(String(format: L("group.subtitleLine"), name, line.text))
                }
                HStack(spacing: 6) {
                    Text(name)
                        .font(.caption.weight(.semibold))
                        .foregroundColor(.white)
                        .lineLimit(1)
                    if isMe && manager.isMuted {
                        Image(systemName: "mic.slash.fill").font(.caption2).foregroundColor(.red)
                    }
                    if !showsVideo {
                        Image(systemName: "video.slash.fill").font(.caption2).foregroundColor(.white.opacity(0.7))
                    }
                    if translation.speaking == userId {
                        Image(systemName: "speaker.wave.2.fill").font(.caption2).foregroundColor(.yellow)
                    }
                    Spacer(minLength: 0)
                    if let statusText {
                        Text(statusText).font(.caption2).foregroundColor(.white.opacity(0.8))
                    }
                }
                .padding(8)
                .background(LinearGradient(colors: [.clear, .black.opacity(0.55)], startPoint: .top, endPoint: .bottom))
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(isSpeaking ? Color.yellow : Color.clear, lineWidth: 3)
        )
        .accessibilityElement(children: .combine)
        .accessibilityLabel(accessibilityText)
    }

    private var statusText: String? {
        guard !isMe, let peer else { return nil }
        switch peer.status {
        case .connecting: return L("group.connecting")
        case .reconnecting: return L("group.reconnecting")
        case .failed: return String(format: L("group.couldNotConnect"), name)
        case .connected: return nil
        }
    }

    private var accessibilityText: String {
        var parts = [name]
        if isSpeaking { parts.append(L("group.speaking")) }
        if let statusText { parts.append(statusText) }
        return parts.joined(separator: ", ")
    }

    private var initialsCircle: some View {
        let initials = name.split(separator: " ").prefix(2).compactMap { $0.first }.map(String.init).joined().uppercased()
        return Text(initials.isEmpty ? "?" : initials)
            .font(.system(size: 34, weight: .semibold))
            .foregroundColor(.white)
            .frame(width: 84, height: 84)
            .background(Circle().fill(Color.accentColor.opacity(0.55)))
            .accessibilityHidden(true)
    }
}

// MARK: - Video views

private struct GroupLocalVideo: UIViewRepresentable {
    func makeUIView(context: Context) -> RTCMTLVideoView {
        let view = RTCMTLVideoView(frame: .zero)
        view.videoContentMode = .scaleAspectFill
        view.transform = SettingsManager.shared.settings.video.mirrorFrontCamera
            ? CGAffineTransform(scaleX: -1, y: 1) : .identity
        GroupCallManager.shared.setLocalRenderer(view)
        return view
    }

    func updateUIView(_ uiView: RTCMTLVideoView, context: Context) {}
}

private struct GroupRemoteVideo: UIViewRepresentable {
    let peerId: String

    func makeUIView(context: Context) -> RTCMTLVideoView {
        let view = RTCMTLVideoView(frame: .zero)
        view.videoContentMode = .scaleAspectFill
        GroupCallManager.shared.setRemoteRenderer(view, for: peerId)
        return view
    }

    func updateUIView(_ uiView: RTCMTLVideoView, context: Context) {}
}

// MARK: - Controls

private struct GroupControlButton: View {
    let icon: String
    let label: String
    let isOn: Bool
    let tint: Color
    let action: () -> Void

    var body: some View {
        Button {
            Haptics.tap()
            action()
        } label: {
            Image(systemName: icon)
                .font(.system(size: 20, weight: .medium))
                .foregroundColor(.white)
                .frame(width: 52, height: 52)
                .background(Circle().fill(isOn ? tint : Color.white.opacity(0.2)))
        }
        .frame(maxWidth: .infinity)
        .accessibilityLabel(label)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}

private struct GroupTranslationChip: View {
    @ObservedObject var translation: GroupTranslationSession

    var body: some View {
        Menu {
            Section(L("group.iSpeak")) {
                ForEach(LiveLanguage.all) { language in
                    Button(language.name) { translation.changeMyLanguage(language) }
                }
            }
            Toggle(L("group.speakAloud"), isOn: Binding(get: { translation.speakAloud },
                                                         set: { translation.setSpeakAloud($0) }))
            Button(translation.isActive ? L("group.translationOff") : L("group.translationOn")) {
                translation.isActive ? translation.stop() : translation.start()
            }
        } label: {
            HStack(spacing: 6) {
                Image(systemName: translation.isActive ? "captions.bubble.fill" : "captions.bubble")
                Text(translation.myLanguage.code.uppercased()).font(.caption.weight(.semibold))
            }
            .foregroundColor(.white)
            .padding(.horizontal, 10)
            .padding(.vertical, 6)
            .background(Color.white.opacity(0.2), in: RoundedRectangle(cornerRadius: 10))
        }
        .accessibilityLabel(L("group.translation"))
    }
}

// MARK: - Incoming

private struct GroupIncomingView: View {
    @ObservedObject var manager: GroupCallManager

    private var hostName: String { manager.hostId.map { manager.name(for: $0) } ?? L("group.someone") }

    private var otherNames: [String] {
        manager.members
            .filter { $0.userId != manager.me && $0.userId != manager.hostId }
            .filter { [GroupMemberState.invited, .ringing, .joined].contains($0.state) }
            .map { manager.name(for: $0.userId) }
    }

    var body: some View {
        VStack(spacing: 24) {
            Spacer()
            Image(systemName: "person.3.fill")
                .font(.system(size: 56))
                .foregroundColor(.white)
                .accessibilityHidden(true)
            Text(String(format: L("group.incomingFrom"), hostName))
                .font(.title2.weight(.semibold))
                .foregroundColor(.white)
                .multilineTextAlignment(.center)
            if !otherNames.isEmpty {
                Text(String(format: L("group.withPeople"), otherNames.joined(separator: ", ")))
                    .font(.subheadline)
                    .foregroundColor(.white.opacity(0.8))
                    .multilineTextAlignment(.center)
            }
            Text(manager.isVideoCall ? L("group.videoCall") : L("group.voiceCall"))
                .font(.footnote)
                .foregroundColor(.white.opacity(0.7))
            Spacer()
            HStack(spacing: 28) {
                incomingButton(icon: "phone.down.fill", color: .red, label: L("group.decline")) {
                    Task { await manager.decline() }
                }
                incomingButton(icon: "phone.fill", color: .green, label: L("group.acceptVoice")) {
                    accept(video: false)
                }
                if manager.isVideoCall {
                    incomingButton(icon: "video.fill", color: .green, label: L("group.acceptVideo")) {
                        accept(video: true)
                    }
                }
            }
            .padding(.bottom, 48)
        }
        .padding(.horizontal, 24)
    }

    private func accept(video: Bool) {
        guard let id = manager.callId else { return }
        // If the iPhone's call banner is also up, answer through it so it closes too.
        if GroupCallPushRouter.shared.answerIfShowing(groupCallId: id) { return }
        Task { await manager.accept(isVideo: video) }
    }

    private func incomingButton(icon: String, color: Color, label: String, action: @escaping () -> Void) -> some View {
        Button {
            Haptics.tap()
            action()
        } label: {
            VStack(spacing: 8) {
                Image(systemName: icon)
                    .font(.system(size: 28, weight: .semibold))
                    .foregroundColor(.white)
                    .frame(width: 72, height: 72)
                    .background(Circle().fill(color))
                Text(label).font(.caption).foregroundColor(.white)
            }
        }
        .accessibilityLabel(label)
    }
}
