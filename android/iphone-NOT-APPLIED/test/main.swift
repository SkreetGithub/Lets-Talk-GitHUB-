import Foundation

@MainActor func wait(_ s: Double) async { try? await Task.sleep(nanoseconds: UInt64(s * 1_000_000_000)) }
@MainActor func hear(_ t: String) async { SpeechRecognizer.hear?(.success(t)); await wait(0.05) }
@MainActor func pause() async { await wait(1.1) }      // longer than the 0.7 s the app waits, plus the server's answer
@MainActor func ends() async { SpeechRecognizer.hear?(.failure(SpeechRecognitionError.finished)); await wait(0.7) }

@MainActor func run() async -> Int32 {
    let s = LiveTranslationSession.shared
    var bad = 0
    func check(_ what: String, _ want: [String], _ got: [String]) {
        let ok = want == got; if !ok { bad += 1 }
        print("\(ok ? "PASS" : "FAIL") \(what)\n     wanted \(want)\n     got    \(got)")
    }
    func begin() async { s.stop(); Backend.asked = []; Backend.takes = 0.15; WebRTCCallManager.shared.subtitles = []; s.start(); await wait(0.05) }
    var arrived: [String] { WebRTCCallManager.shared.subtitles }

    await begin()
    await hear("see you at noon"); await pause(); await hear("see you at noon at the station"); await pause()
    check("0. words that never change are sent once", ["see you at noon", "at the station"], Backend.asked)

    let talk = "hi mom how are you doing today I wanted to tell you about the new apartment it has two bedrooms and a small kitchen"
    await begin()
    await hear(talk); await pause()
    await hear(talk.replacingOccurrences(of: "hi mom", with: "Hi, mom") + " come and see it"); await pause()
    check("1. LT-11: one comma changed at the start, four new words", [talk, "come and see it"], Backend.asked)
    print("LETTERS 1: \(Backend.asked.map(\.count).reduce(0, +)) sent to the translation service, \(talk.count + 16) spoken")

    await begin()
    await hear("I went to the stork"); await pause(); await hear("I went to the store yesterday"); await pause()
    check("2. a corrected last word goes out again, not the sentence", ["I went to the stork", "store yesterday"], Backend.asked)

    await begin()
    Backend.takes = 1
    await hear("the doctor said"); await wait(0.9)          // it is being translated now
    await hear("the doctor said he is fine"); await wait(3.2)
    check("3. going on talking while my words are being translated loses nothing", ["the doctor said", "he is fine"], arrived)
    check("3b. and gives no false alarm", [], s.errorMessage.map { [$0] } ?? [])

    await begin()
    await hear("yes"); await pause(); await ends(); await hear("yes"); await pause()
    check("4. the same word again after the recognizer started again", ["yes", "yes"], arrived)

    await begin()
    await hear("yes I will be there"); await pause(); await ends(); await hear("yes I will bring the soup"); await pause()
    check("5. a new text that begins like the last one is sent whole", ["yes I will be there", "yes I will bring the soup"], arrived)

    await begin()
    await hear("this is private"); s.setMuted(true); await pause()
    check("6. muted before it went out: not sent", [], arrived)
    s.setMuted(false)

    await begin()
    await hear("今日は"); await pause(); await hear("今日は、元気です"); await pause()
    check("7. Japanese", ["今日は", "元気です"], Backend.asked)
    s.stop()
    print("RESULT: \(bad) wrong")
    return bad == 0 ? 0 : 1
}
Task { @MainActor in exit(await run()) }
RunLoop.main.run()
