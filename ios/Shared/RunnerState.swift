import Foundation
import Network

/// What the runner says about itself. Nil means it is not there.
struct RunnerState: Decodable {
    var running: Bool
    var status: String
    var question: String?
    /// The last command and the same in words, such as "tap" and "Tapping Appearance".
    var step: String?
    var doing: String?
    var steps: Int

    /// The runner passes its address when it launches the app. Kept for when the user reopens the app themselves.
    @discardableResult static func send(_ request: [String: String]) async -> RunnerState? {
        let environment = ProcessInfo.processInfo.environment
        for name in ["MINISKYE_PORT", "MINISKYE_TOKEN"] {
            if let value = environment[name] { UserDefaults.standard.set(value, forKey: name) }
        }
        guard let token = UserDefaults.standard.string(forKey: "MINISKYE_TOKEN"),
              let port = UserDefaults.standard.string(forKey: "MINISKYE_PORT").flatMap(NWEndpoint.Port.init),
              var body = try? JSONEncoder().encode(request.merging(["token": token]) { $1 }) else { return nil }
        body.append(UInt8(ascii: "\n"))
        let connection = NWConnection(host: .ipv4(.loopback), port: port, using: .tcp)
        defer { connection.cancel() }
        connection.start(queue: .global())
        let timeout = Task { try await Task.sleep(for: .seconds(3)); connection.cancel() }
        defer { timeout.cancel() }
        let data: Data? = await withCheckedContinuation { done in
            connection.send(content: body, completion: .contentProcessed { error in
                if error != nil { return done.resume(returning: nil) }
                connection.receiveMessage { data, _, _, _ in done.resume(returning: data) }
            })
        }
        return data.flatMap { try? JSONDecoder().decode(RunnerState.self, from: $0) }
    }
}
