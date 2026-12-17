import AVFoundation
import Speech

/// Ears and mouth, using the iPhone's own speech services.
@MainActor final class Voice: NSObject, AVSpeechSynthesizerDelegate {
    private let engine = AVAudioEngine()
    private let speaker = AVSpeechSynthesizer()
    private var task: SFSpeechRecognitionTask?
    private var silence: Task<Void, Never>?
    private var afterSpeaking: (() -> Void)?

    override init() {
        super.init()
        speaker.delegate = self
    }

    /// `onWords` gets every guess, with true for the final one. `onFail` gets a reason for the user.
    func listen(onReady: @escaping () -> Void, onFail: @escaping (String) -> Void, onWords: @escaping (String, Bool) -> Void) {
        quiet()
        Task {
            guard await AVAudioApplication.requestRecordPermission(),
                  await withCheckedContinuation({ done in SFSpeechRecognizer.requestAuthorization { done.resume(returning: $0 == .authorized) } })
            else { return onFail("Allow the microphone and speech recognition for MiniSkye in Settings first.") }
            guard let recognizer = SFSpeechRecognizer(), recognizer.isAvailable else { return onFail("Speech recognition is not available.") }
            let request = SFSpeechAudioBufferRecognitionRequest()
            request.requiresOnDeviceRecognition = recognizer.supportsOnDeviceRecognition
            do {
                let session = AVAudioSession.sharedInstance()
                try session.setCategory(.playAndRecord, mode: .measurement, options: [.duckOthers, .defaultToSpeaker])
                try session.setActive(true)
                let format = engine.inputNode.outputFormat(forBus: 0)
                guard format.sampleRate > 0 else { return onFail("No microphone found.") }
                Self.feed(engine.inputNode, format, request)
                try engine.start()
            } catch {
                quiet()
                return onFail("The microphone did not start: \(error.localizedDescription)")
            }
            onReady()
            var words = ""
            let finish = { [weak self] in
                self?.quiet()
                if words.isEmpty { onFail("I did not hear anything.") } else { onWords(words, true) }
            }
            // iOS never decides by itself that a sentence is over, so a short silence does.
            let wait = { [weak self] (seconds: Double) in
                self?.silence?.cancel()
                self?.silence = Task {
                    try? await Task.sleep(for: .seconds(seconds))
                    if !Task.isCancelled { finish() }
                }
            }
            wait(6)
            task = recognizer.recognitionTask(with: request) { result, _ in
                guard let text = result?.bestTranscription.formattedString, !text.isEmpty else { return }
                Task { @MainActor [weak self] in
                    guard self?.task != nil else { return }
                    words = text
                    onWords(text, false)
                    wait(1.3)
                }
            }
        }
    }

    /// The microphone calls back on its own thread, so this must not be tied to the main one.
    private nonisolated static func feed(_ input: AVAudioInputNode, _ format: AVAudioFormat, _ request: SFSpeechAudioBufferRecognitionRequest) {
        input.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in request.append(buffer) }
    }

    func speak(_ text: String, then: (() -> Void)? = nil) {
        quiet()
        afterSpeaking = then
        try? AVAudioSession.sharedInstance().setCategory(.playback, options: .duckOthers)
        speaker.speak(AVSpeechUtterance(string: text))
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
        Task { @MainActor in
            let next = afterSpeaking
            afterSpeaking = nil
            next?()
        }
    }

    /// Stops listening and speaking.
    func quiet() {
        afterSpeaking = nil
        speaker.stopSpeaking(at: .immediate)
        silence?.cancel()
        task?.cancel()
        task = nil
        if engine.isRunning { engine.stop() }
        engine.inputNode.removeTap(onBus: 0)
    }
}
