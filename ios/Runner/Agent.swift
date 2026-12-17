import Foundation

struct Screen {
    let jpeg: Data
    let width: Int
    let height: Int
    let elements: String
    let sameAsBefore: Bool
}

/// What the loop needs from the phone. Coordinates are pixels in the last picture.
@MainActor protocol Phone: AnyObject {
    /// Names that `open` understands.
    var apps: [String] { get }
    /// Waits for the screen to stop moving, then takes a picture.
    func look() async throws -> Screen
    /// Runs one command. Returns nil if it worked, or a note for the model.
    func run(_ command: Command) async throws -> String?
    /// Waits until the user answers.
    func ask(_ question: String) async throws -> String
    func show(_ status: String)
}

/// Look, stream commands, run each line as it arrives, repeat. The Android twin is Agent.kt.
@MainActor final class Agent {
    private let maxTurns = 60
    private let maxRepeats = 5
    // shortcut: the log keeps the newest 8,000 characters, summarize it if tasks outgrow that
    private let maxLog = 8_000

    private let phone: Phone
    private let server: Server
    private let prompt: String
    private let task: String
    private var log = ""

    // One reply
    private var commands = 0
    private var done = ""
    private var touched = false
    private var skipRest = false
    private var result: String?
    private var pending = ""

    init(phone: Phone, server: Server, prompt: String, task: String) {
        (self.phone, self.server, self.prompt, self.task) = (phone, server, prompt, task)
    }

    /// Returns the outcome in words for the user.
    func run() async throws -> String {
        var previous = "", repeats = 0
        for _ in 0..<maxTurns {
            let screen = try await phone.look()
            if screen.sameAsBefore && !log.isEmpty { note("the screen looks the same as before these commands") }
            (commands, done, touched, skipRest, result, pending) = (0, "", false, false, nil, "")
            try await askWithRetry(screen)
            if let result { return result }
            if commands == 0 { note("your reply had no valid command") }
            repeats = done == previous ? repeats + 1 : 0
            previous = done
            if repeats == maxRepeats { return "Stopped, because the model kept repeating the same step." }
            if repeats > 0 { note("you sent exactly the same commands again. If the screen shows that the task is complete, reply with done. Otherwise do something different") }
            log += "-- new picture --\n"
        }
        return "Stopped after \(maxTurns) steps without finishing."
    }

    private func askWithRetry(_ screen: Screen) async throws {
        let text = "Task: \(task)\n\nLog:\n\(log.isEmpty ? "(nothing yet, so open the right app first)\n\nInstalled apps: \(phone.apps.joined(separator: ", "))" : String(log.suffix(maxLog)))\n\n"
            + "The picture is \(screen.width)x\(screen.height)."
            + (screen.elements.isEmpty ? "" : "\nElements on screen, by center:\n\(screen.elements)")
        for attempt in 1... {
            do {
                try await server.ask(system: prompt, text: text, jpeg: screen.jpeg) { piece in
                    pending += piece
                    while let end = pending.firstIndex(of: "\n") {
                        let line = String(pending[..<end])
                        pending = String(pending[pending.index(after: end)...])
                        try await execute(line)
                    }
                }
                return try await execute(pending)
            } catch let error where error is ServerError || error is URLError {
                try Task.checkCancellation()
                // Once a command has run, the screen moved on, so take a new picture instead of asking again.
                if commands > 0 { return note("the connection dropped in the middle of your reply") }
                let status = (error as? ServerError)?.status ?? 500
                if (status != 429 && status < 500) || attempt == 3 { throw error }
                try await Task.sleep(for: .seconds(attempt))
            }
        }
    }

    private func execute(_ line: String) async throws {
        try Task.checkCancellation()
        guard !skipRest, let command = Command(line) else { return }
        commands += 1
        done += line.trimmingCharacters(in: .whitespacesAndNewlines) + "\n"
        log += line.trimmingCharacters(in: .whitespacesAndNewlines) + "\n"
        switch command.name {
        case "say": phone.show(command.text)
        case "ask":
            log += "user: \(try await phone.ask(command.text))\n"
            skipRest = true
        case "done":
            // The model wrote this before it could see what its commands did.
            if touched { note("not finished yet: check the new picture before done") } else { result = command.text }
            skipRest = true
        default:
            touched = true
            if let problem = try await phone.run(command) {
                note(problem)
                skipRest = true // later lines assumed this one worked
            }
        }
    }

    private func note(_ text: String) { log += "! \(text)\n" }
}
