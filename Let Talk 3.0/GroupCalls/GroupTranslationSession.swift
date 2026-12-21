import Foundation
import AVFoundation

// MARK: - Live translation in group calls (docs/GROUP_CALLS_SPEC.md §5)
//
// Send once, translate on receive: my speech is recognized once on this phone and my ORIGINAL
// words go to every peer ("subtitle" packet without "translated"). Each receiver translates into
// its own language with the existing `translate` function. Subtitles are per speaker; only one
// translated voice plays at a time (the active speaker), never two at once.
//
// Separate from the 1-on-1 LiveTranslationSession (which stays untouched). It reuses the same
// building blocks: SpeechRecognizer, Backend.translate, Backend.speak and LiveLanguage.

@MainActor
final class GroupTranslationSession: ObservableObject {
    static let shared = GroupTranslationSession()

    struct Line: Equatable {
        let text: String
        let original: String
    }

    @Published private(set) var isActive = false
    @Published private(set) var isMuted = false
    @Published var speakAloud = true
    @Published private(set) var mySpeech = ""
    /// Latest line per speaker (user id), already in my language.
    @Published private(set) var lines: [String: Line] = [:]
    /// Whose translated voice is playing.
    @Published private(set) var speaking: String?
    @Published var errorMessage: String?
    @Published private(set) var myLanguage: LiveLanguage = LiveLanguage.named(code: SettingsManager.shared.settings.language)
        ?? LiveLanguage.all[0]

    private struct Packet: Codable {
        let type: String
        var lang: String? = nil
        var source: String? = nil
        var original: String? = nil
        var translated: String? = nil
        var voice: String? = nil
        var name: String? = nil
        var seq: Int? = nil
    }

    private struct QueueItem {
        let speaker: String
        let text: String
        let voice: String?
        let at: Date
    }

    private let recognizer = SpeechRecognizer()
    private let synthesizer = AVSpeechSynthesizer()
    private var player: AVAudioPlayer?
    private var playbackTask: Task<Void, Never>?
    private var queue: [QueueItem] = []
    private var isPlaying = false
    private var peerLanguages: [String: String] = [:]
    private var peerVoices: [String: String] = [:]
    private var translatedSeq: Set<String> = []
    private var clearTasks: [String: Task<Void, Never>] = [:]
    private var debounceTask: Task<Void, Never>?
    private var lastSent = ""
    private var seq = 0
    private var ignoreSpeechUntil = Date.distantPast
    private var callRunning = false

    private var myVoiceId: String? { AuthManager.shared.currentUser?.effectiveVoiceId }
    private var myName: String? { AuthManager.shared.currentUser?.name }

    private init() {}

    // MARK: Lifecycle (driven by GroupCallManager)

    func callDidStart() {
        callRunning = true
        if let saved = LiveLanguage.named(code: SettingsManager.shared.settings.language) { myLanguage = saved }
        speakAloud = SettingsManager.shared.settings.translation.voiceEnabled
        start()
    }

    func callDidEnd() {
        callRunning = false
        stop()
        peerLanguages = [:]
        peerVoices = [:]
        translatedSeq = []
    }

    /// Starts listening (asks for AI consent first, like 1-on-1).
    func start() {
        guard callRunning, !isActive else { return }
        guard AIConsent.shared.requireConsent() else { return }
        isActive = true
        errorMessage = nil
        lastSent = ""
        broadcast(langPacket())
        listen()
    }

    func stop() {
        isActive = false
        debounceTask?.cancel()
        recognizer.stopRecording()
        stopVoice()
        for task in clearTasks.values { task.cancel() }
        clearTasks = [:]
        lines = [:]
        mySpeech = ""
        lastSent = ""
    }

    func setMuted(_ muted: Bool) {
        guard muted != isMuted else { return }
        isMuted = muted
        guard isActive else { return }
        if muted {
            debounceTask?.cancel()
            recognizer.stopRecording()
            mySpeech = ""
            lastSent = ""
        } else {
            lastSent = ""
            listen()
        }
    }

    func setSpeakAloud(_ on: Bool) {
        speakAloud = on
        if !on { queue.removeAll(); stopVoice() }
    }

    func changeMyLanguage(_ language: LiveLanguage) {
        myLanguage = language
        if SettingsManager.shared.settings.language != language.code {
            SettingsManager.shared.setLanguage(language.code)
        }
        guard isActive else { return }
        recognizer.stopRecording()
        broadcast(langPacket())
        listen()
    }

    func channelOpened(_ peerId: String) {
        guard isActive, let data = encode(langPacket()) else { return }
        GroupCallManager.shared.send(data, to: peerId)
    }

    func peerLeft(_ peerId: String) {
        lines[peerId] = nil
        clearTasks[peerId]?.cancel()
        clearTasks[peerId] = nil
        queue.removeAll { $0.speaker == peerId }
    }

    // MARK: My speech -> every peer (original words only)

    private func langPacket() -> Packet {
        Packet(type: "lang", lang: myLanguage.code, voice: myVoiceId, name: myName)
    }

    private func listen() {
        guard isActive, !isMuted else { return }
        recognizer.startRecording(language: myLanguage.locale) { [weak self] result in
            Task { @MainActor in
                guard let self, self.isActive else { return }
                if self.isMuted { self.recognizer.stopRecording(); return }
                switch result {
                case .success(let text):
                    self.handlePartial(text)
                case .failure(let error):
                    // The recognizer stops after silence; restart while the call runs.
                    if (error as? SpeechRecognitionError) == .notAuthorized {
                        self.errorMessage = L("group.translationNeedsMic")
                        return
                    }
                    let busy = (error as? SpeechRecognitionError) == .audioEngineError
                    try? await Task.sleep(nanoseconds: busy ? 3_000_000_000 : 400_000_000)
                    if self.isActive && !self.isMuted { self.listen() }
                }
            }
        }
    }

    private func handlePartial(_ text: String) {
        guard !isMuted, Date() >= ignoreSpeechUntil else { return }   // echo guard
        mySpeech = text
        debounceTask?.cancel()
        debounceTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 700_000_000)
            guard !Task.isCancelled else { return }
            self?.flush()
        }
    }

    private func flush() {
        guard !isMuted else { return }
        let text = mySpeech.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, text != lastSent else { return }
        let chunk: String
        if text.hasPrefix(lastSent) {
            chunk = String(text.dropFirst(lastSent.count)).trimmingCharacters(in: .whitespacesAndNewlines)
        } else {
            chunk = text
        }
        lastSent = text
        guard !chunk.isEmpty else { return }
        seq += 1
        broadcast(Packet(type: "subtitle", source: myLanguage.code, original: chunk, voice: myVoiceId, seq: seq))
    }

    // MARK: Peers -> me

    func handle(from peerId: String, data: Data) {
        guard let packet = try? JSONDecoder().decode(Packet.self, from: data) else { return }
        switch packet.type {
        case "lang":
            if let lang = packet.lang { peerLanguages[peerId] = lang }
            if let voice = packet.voice { peerVoices[peerId] = voice }
        case "subtitle":
            guard let original = packet.original, !original.isEmpty else { return }
            if let seq = packet.seq {
                let key = "\(peerId)#\(seq)"
                guard !translatedSeq.contains(key) else { return }
                translatedSeq.insert(key)
            }
            let source = packet.source ?? peerLanguages[peerId]
            let mine = myLanguage.code
            let needsTranslation = source.map { String($0.prefix(2)) != mine } ?? true
            let voice = packet.voice ?? peerVoices[peerId]
            Task { [weak self] in
                guard let self else { return }
                var text = original
                if needsTranslation {
                    do {
                        let response = try await Backend.translate(text: original, source: source, target: mine)
                        if !response.translatedText.isEmpty { text = response.translatedText }
                    } catch {
                        self.errorMessage = L("group.translationUnavailable")
                    }
                }
                guard self.callRunning else { return }
                self.show(text, original: original, from: peerId)
                if self.speakAloud && needsTranslation && SettingsManager.shared.settings.translation.voiceEnabled {
                    self.enqueue(QueueItem(speaker: peerId, text: text, voice: voice, at: Date()))
                }
            }
        default:
            break
        }
    }

    private func show(_ text: String, original: String, from peerId: String) {
        lines[peerId] = Line(text: text, original: original)
        clearTasks[peerId]?.cancel()
        clearTasks[peerId] = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 6_000_000_000)
            guard !Task.isCancelled else { return }
            self?.lines[peerId] = nil
        }
    }

    // MARK: One translated voice at a time (spec §5)

    private func enqueue(_ item: QueueItem) {
        // Only the active speaker is voiced: drop what the previous speaker still had queued.
        queue.removeAll { $0.speaker != item.speaker }
        queue.append(item)
        if queue.count > 3 { queue.removeFirst(queue.count - 3) }
        playNext()
    }

    private func playNext() {
        guard !isPlaying else { return }
        let now = Date()
        queue.removeAll { now.timeIntervalSince($0.at) > 8 }
        guard !queue.isEmpty else {
            speaking = nil
            return
        }
        let item = queue.removeFirst()
        isPlaying = true
        speaking = item.speaker
        GroupCallManager.shared.setPeerVolume(item.speaker, 0.25)
        ignoreSpeechUntil = Date().addingTimeInterval(Double(item.text.count) * 0.08 + 0.8)
        playbackTask = Task { [weak self] in
            guard let self else { return }
            var duration = Double(item.text.count) * 0.08 + 0.8
            var played = false
            if let voice = item.voice {
                do {
                    let audio = try await Backend.speak(text: item.text, voiceId: voice, language: self.myLanguage.code)
                    if !Task.isCancelled, self.callRunning {
                        let next = try AVAudioPlayer(data: audio)
                        next.volume = Float(SettingsManager.shared.settings.audio.volume)
                        next.prepareToPlay()
                        next.play()
                        self.player = next
                        duration = next.duration
                        played = true
                    }
                } catch {
                    debugLog("[group] translated voice unavailable, using device voice: \(error)")
                }
            }
            if !played && !Task.isCancelled && self.callRunning {
                let utterance = AVSpeechUtterance(string: item.text)
                utterance.voice = AVSpeechSynthesisVoice(language: self.myLanguage.locale)
                utterance.rate = 0.5
                self.synthesizer.speak(utterance)
            }
            self.ignoreSpeechUntil = max(self.ignoreSpeechUntil, Date().addingTimeInterval(duration + 0.5))
            try? await Task.sleep(nanoseconds: UInt64(max(0.5, duration + 0.2) * 1_000_000_000))
            guard !Task.isCancelled else { return }   // stopVoice() already reset everything
            self.finishedPlaying(item.speaker)
        }
    }

    private func finishedPlaying(_ speaker: String) {
        GroupCallManager.shared.setPeerVolume(speaker, 1)
        player = nil
        isPlaying = false
        playNext()
    }

    private func stopVoice() {
        playbackTask?.cancel()
        playbackTask = nil
        player?.stop()
        player = nil
        synthesizer.stopSpeaking(at: .immediate)
        if let speaking { GroupCallManager.shared.setPeerVolume(speaking, 1) }
        speaking = nil
        isPlaying = false
        queue.removeAll()
    }

    // MARK: Helpers

    private func encode(_ packet: Packet) -> Data? {
        try? JSONEncoder().encode(packet)
    }

    private func broadcast(_ packet: Packet) {
        guard let data = encode(packet) else { return }
        GroupCallManager.shared.broadcast(data)
    }
}
