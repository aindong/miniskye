import Foundation

struct ServerError: LocalizedError {
    let status: Int
    let message: String
    var errorDescription: String? { message }
}

/// A model behind either Anthropic's Messages API or any server with /chat/completions.
struct Server {
    let address: String
    let key: String
    let model: String

    /// Streams the reply to `onText` as it is written.
    @MainActor
    func ask(system: String, text: String, jpeg: Data, onText: (String) async throws -> Void) async throws {
        guard isSafeServer(address), let base = URL(string: address) else {
            throw ServerError(status: 400, message: "Use https, or http on your own network.")
        }
        let claude = base.host() == "api.anthropic.com"
        var request = URLRequest(url: base.appending(path: claude ? "messages" : "chat/completions"), timeoutInterval: 60)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        if claude {
            request.setValue(key, forHTTPHeaderField: "x-api-key")
            request.setValue("2026-10-21", forHTTPHeaderField: "anthropic-version")
        } else if !key.isEmpty {
            request.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization")
        }
        let image = jpeg.base64EncodedString()
        request.httpBody = try JSONSerialization.data(
            withJSONObject: claude ? claudeBody(system, text, image) : chatBody(system, text, image))

        let (bytes, response) = try await URLSession.shared.bytes(for: request, delegate: NoRedirects())
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard status == 200 else {
            var body = ""
            for try await line in bytes.lines { body += line }
            throw ServerError(status: status, message: errorMessage(json(body)) ?? "The server answered \(status).")
        }
        for try await line in bytes.lines where line.hasPrefix("data:") {
            let data = line.dropFirst(5).trimmingCharacters(in: .whitespaces)
            if data == "[DONE]" { break }
            let event = json(data)
            if let message = errorMessage(event) { throw ServerError(status: 502, message: message) }
            let delta = claude ? event["delta"] as? [String: Any]
                : (event["choices"] as? [[String: Any]])?.first?["delta"] as? [String: Any]
            if delta?["stop_reason"] as? String == "refusal" {
                throw ServerError(status: 400, message: "The model declined this task.")
            }
            if let piece = delta?[claude ? "text" : "content"] as? String, !piece.isEmpty { try await onText(piece) }
        }
    }

    private func claudeBody(_ system: String, _ text: String, _ image: String) -> [String: Any] {
        ["model": model, "max_tokens": 8192, "stream": true, "system": system, "output_config": ["effort": "low"],
         "messages": [["role": "user", "content": [
            ["type": "image", "source": ["type": "base64", "media_type": "image/jpeg", "data": image]],
            ["type": "text", "text": text],
         ]]]]
    }

    private func chatBody(_ system: String, _ text: String, _ image: String) -> [String: Any] {
        var body: [String: Any] = ["model": model, "stream": true, "messages": [
            ["role": "system", "content": system],
            ["role": "user", "content": [
                ["type": "image_url", "image_url": ["url": "data:image/jpeg;base64,\(image)"]],
                ["type": "text", "text": text],
            ]],
        ]]
        if model.hasPrefix("gpt-") { body["reasoning_effort"] = "low" }
        return body
    }

    private func json(_ text: String) -> [String: Any] {
        (try? JSONSerialization.jsonObject(with: Data(text.utf8))) as? [String: Any] ?? [:]
    }

    private func errorMessage(_ json: [String: Any]) -> String? {
        (json["error"] as? [String: Any])?["message"] as? String ?? json["error"] as? String
    }
}

/// A redirect could carry the key to another host.
private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? { nil }
}
