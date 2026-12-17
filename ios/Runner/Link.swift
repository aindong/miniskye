import Foundation
import Network

/// The app's side of the conversation: one JSON request and one JSON reply per connection, on this phone only.
final class Link: @unchecked Sendable {
    struct Request: Decodable {
        let token, action: String
        var task, server, key, model, text, island: String?
    }

    struct State: Encodable {
        var running = false
        var status = ""
        var question: String?
        var step: String?
        var doing: String?
        var steps = 0
    }

    let token = UUID().uuidString // other apps on the phone can reach the port, but not guess this
    private let listener: NWListener
    private let queue = DispatchQueue(label: "link")
    private let lock = NSLock()
    private var state = State()
    private var islandSeen = Date.distantPast
    private var appSeen = false

    /// The app is awake and can ask and report through the Dynamic Island. iOS may still put it to sleep.
    var hasIsland: Bool { lock.withLock { -islandSeen.timeIntervalSinceNow < 2 } }
    /// The app knows the address of this runner.
    var hasApp: Bool { lock.withLock { appSeen } }
    private let onRequest: (Request) -> Void

    init(onRequest: @escaping (Request) -> Void) throws {
        self.onRequest = onRequest
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: .ipv4(.loopback), port: .any)
        listener = try NWListener(using: parameters)
    }

    /// Returns the port.
    func start() async throws -> UInt16 {
        listener.newConnectionHandler = { [weak self] in self?.serve($0) }
        return try await withCheckedThrowingContinuation { done in
            listener.stateUpdateHandler = { [listener] state in
                switch state {
                case .ready: listener.stateUpdateHandler = nil; done.resume(returning: listener.port!.rawValue)
                case .failed(let error): listener.stateUpdateHandler = nil; done.resume(throwing: error)
                default: break
                }
            }
            listener.start(queue: queue)
        }
    }

    func update(_ change: (inout State) -> Void) { lock.withLock { change(&state) } }

    private func serve(_ connection: NWConnection) {
        connection.start(queue: queue)
        receive(connection, Data())
    }

    private func receive(_ connection: NWConnection, _ soFar: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { [self] data, _, finished, error in
            let all = soFar + (data ?? Data())
            guard let end = all.firstIndex(of: UInt8(ascii: "\n")) else {
                if finished || error != nil || all.count > 65_536 { connection.cancel() } else { receive(connection, all) }
                return
            }
            guard let request = try? JSONDecoder().decode(Request.self, from: all[..<end]), request.token == token else {
                return connection.cancel()
            }
            lock.withLock { appSeen = true }
            if let island = request.island { lock.withLock { islandSeen = island == "yes" ? .now : .distantPast } }
            onRequest(request)
            let reply = (try? JSONEncoder().encode(lock.withLock { state })) ?? Data()
            connection.send(content: reply, isComplete: true, completion: .contentProcessed { _ in connection.cancel() })
        }
    }
}
