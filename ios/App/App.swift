import Security
import SwiftUI

@main struct MiniSkyeApp: App {
    var body: some Scene { WindowGroup { MainView() } }
}

private struct Preset: Hashable {
    let name, server, model: String

    static let all = [
        Preset(name: "Claude or Codex login on my computer", server: "http://192.168.1.2:8765/v1", model: "claude-opus-5-5"),
        Preset(name: "Claude API key", server: "https://api.anthropic.com/v1", model: "claude-opus-5-5"),
        Preset(name: "OpenAI API key", server: "https://api.openai.com/v1", model: "gpt-6.1-terra"),
        Preset(name: "Open model (Ollama, vLLM, LM Studio)", server: "http://192.168.1.2:11434/v1", model: "qwen3-vl"),
    ]
}

private struct MainView: View {
    @AppStorage("preset") private var preset = 0
    @AppStorage("server") private var server = Preset.all[0].server
    @AppStorage("model") private var model = Preset.all[0].model
    @State private var key = Keychain.key
    @State private var task = ""
    @State private var reply = ""
    @State private var state: RunnerState?
    @Environment(\.scenePhase) private var phase
    @FocusState private var typing: Bool
    @State private var voice = Voice()
    /// The task was spoken, so speak back.
    @State private var spoken = false
    @State private var hearing: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("What should your phone do?", text: $task, axis: .vertical).lineLimit(3...6).focused($typing)
                    if state?.running == true {
                        Button("Stop", role: .destructive) { send(["action": "stop"]) }
                    } else {
                        Button("Start") {
                            spoken = false
                            start()
                        }
                        .disabled(state == nil || task.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || model.isEmpty)
                        Button("Talk", systemImage: "mic") {
                            typing = false
                            listen { words in
                                task = words
                                spoken = true
                                start()
                            }
                        }
                        .disabled(state == nil || model.isEmpty)
                    }
                } footer: {
                    Text(hearing ?? state?.status ?? "Not connected. On your Mac, run ios/run.sh and keep it running.")
                }
                Section {
                    Picker("Connect with", selection: $preset) {
                        ForEach(Preset.all.indices, id: \.self) { Text(Preset.all[$0].name) }
                    }
                    .pickerStyle(.navigationLink)
                    TextField("Server", text: $server).keyboardType(.URL)
                    SecureField("Key", text: $key)
                    TextField("Model name", text: $model)
                } header: {
                    Text("Model")
                } footer: {
                    Text("During a task, pictures of your screen go to this server. To stop, tap the Dynamic Island or open MiniSkye.")
                }
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
            }
            .navigationTitle("MiniSkye")
        }
        .onChange(of: preset) {
            server = Preset.all[preset].server
            model = Preset.all[preset].model
            key = "" // so one service's key is never sent to another
        }
        .onChange(of: key) { Keychain.key = key }
        .alert(state?.question ?? "", isPresented: .constant(state?.question != nil)) {
            TextField("Or type an answer", text: $reply)
            Button("Yes") { answer("Yes") }
            Button("No", role: .cancel) { answer("No") }
            Button("Reply") { answer(reply.isEmpty ? "No" : reply) }
        }
        .onChange(of: state?.running) { before, now in
            if spoken, before == true, now == false, let result = state?.status, result != "Stopped." { voice.speak(result) }
        }
        .onChange(of: state?.question) { _, question in
            guard spoken, let question else { return }
            voice.speak(question) { listen { answer($0) } }
        }
        .task { if state?.running != true { await Island.clear() } }
        .task(id: phase) {
            while phase == .active, !Task.isCancelled {
                state = await RunnerState.send(["action": "state"])
                try? await Task.sleep(for: .milliseconds(400))
            }
        }
    }

    private func start() {
        typing = false
        let request = ["action": "start", "task": task, "server": server, "key": key, "model": model]
        Task {
            Island.follow(task, quiet: spoken)
            state = await RunnerState.send(request)
        }
    }

    private func listen(then: @escaping (String) -> Void) {
        voice.listen(onReady: { hearing = "Listening…" }, onFail: { hearing = $0 }) { words, final in
            hearing = final ? nil : words
            if final { then(words) }
        }
    }

    private func answer(_ text: String) {
        voice.quiet()
        hearing = nil
        state?.question = nil
        reply = ""
        send(["action": "answer", "text": text])
    }

    private func send(_ request: [String: String]) { Task { state = await RunnerState.send(request) } }
}

private enum Keychain {
    private static let item: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: "dev.miniskye.key"]

    static var key: String {
        get {
            var result: CFTypeRef?
            SecItemCopyMatching(item.merging([kSecReturnData: true]) { $1 } as CFDictionary, &result)
            return (result as? Data).flatMap { String(data: $0, encoding: .utf8) } ?? ""
        }
        set {
            SecItemDelete(item as CFDictionary)
            guard !newValue.isEmpty else { return }
            SecItemAdd(item.merging([kSecValueData: Data(newValue.utf8),
                                     kSecAttrAccessible: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]) { $1 } as CFDictionary, nil)
        }
    }
}
