import ActivityKit
import AppIntents

/// One task in the Dynamic Island and on the Lock Screen.
struct TaskActivity: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        enum Mood: Codable { case working, asking, done }
        var mood: Mood
        var text: String
        var doing: String?
        var symbol: String
        var steps: Int
    }

    let task: String
    let started: Date
}

/// Both run inside the app, which is awake during a task, so the user never has to leave what is on screen.
struct StopIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Stop the task"
    static let isDiscoverable = false

    func perform() async -> some IntentResult {
        await RunnerState.send(["action": "stop"])
        return .result()
    }
}

struct AnswerIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Answer MiniSkye"
    static let isDiscoverable = false
    @Parameter(title: "Answer") var answer: String

    init() {}
    init(_ answer: String) { self.answer = answer }

    func perform() async -> some IntentResult {
        await RunnerState.send(["action": "answer", "text": answer])
        return .result()
    }
}
