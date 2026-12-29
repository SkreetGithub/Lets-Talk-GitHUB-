// Stand-ins for the iPhone and the rest of the app, so the REAL LiveTranslationSession can run on a computer without an iPhone.
import Foundation

protocol ObservableObject {}
@propertyWrapper struct Published<T> { var wrappedValue: T; init(wrappedValue: T) { self.wrappedValue = wrappedValue } }
func debugLog(_ items: Any...) {}

final class AVSpeechSynthesizer { enum Boundary { case immediate }; func stopSpeaking(at: Boundary) {}; func speak(_ u: AVSpeechUtterance) {} }
final class AVSpeechUtterance { init(string: String) {}; var voice: AVSpeechSynthesisVoice?; var rate: Float = 0 }
final class AVSpeechSynthesisVoice { init?(language: String) {} }

struct Settings { struct Translation { var voiceEnabled = false }; var language = "en"; var translation = Translation() }
final class SettingsManager { static let shared = SettingsManager(); var settings = Settings(); func setLanguage(_ c: String) { settings.language = c } }
struct User { var effectiveVoiceId: String? = "male-1" }
final class AuthManager { static let shared = AuthManager(); var currentUser: User? = User() }
final class AIConsent { static let shared = AIConsent(); func requireConsent() -> Bool { true } }
final class TranslatedVoicePlayer { static let shared = TranslatedVoicePlayer(); func stop() {}; func speak(_ t: String, voiceId: String, language: String) async throws -> Double { 1 } }

enum SpeechRecognitionError: Error { case notAuthorized, recognizerNotAvailable, audioEngineError, finished }
final class SpeechRecognizer {
    static var hear: ((Result<String, Error>) -> Void)?
    static var sessions = 0
    func startRecording(language: String, completion: @escaping (Result<String, Error>) -> Void) { Self.sessions += 1; Self.hear = completion }
    func stopRecording() { Self.hear = nil }
}

final class WebRTCCallManager {
    static let shared = WebRTCCallManager()
    var subtitles: [String] = []        // the original words of every subtitle that reached the other phone
    func setRemoteVoiceVolume(_ v: Float) {}
    func sendData(_ d: Data) {
        guard let o = try? JSONSerialization.jsonObject(with: d) as? [String: Any], o["type"] as? String == "subtitle" else { return }
        subtitles.append(o["original"] as? String ?? "?")
    }
}

/// Counts what is asked. Like URLSession.data(for:), it throws when its task is cancelled while it waits.
@MainActor enum Backend {
    struct Answer { let translatedText: String }
    static var asked: [String] = []
    static var takes = 0.15
    static func translate(text: String, source: String?, target: String) async throws -> Answer {
        asked.append(text)
        try await Task.sleep(nanoseconds: UInt64(takes * 1_000_000_000))
        return Answer(translatedText: text)
    }
}
