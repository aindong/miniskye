import Foundation

/// One line of the model's reply. The language is described in shared/prompt.txt.
struct Command {
    let name: String
    var numbers: [Int] = []
    var text = ""

    /// Nil for anything that is not a command. Models sometimes mix in prose, and that must never act.
    init?(_ line: String) {
        let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
        let parts = trimmed.split(separator: " ", maxSplits: 1)
        guard let first = parts.first else { return nil }
        name = String(first)
        let rest = parts.count > 1 ? parts[1].trimmingCharacters(in: .whitespaces) : ""
        let point = #"\d{1,5}\s*,\s*\d{1,5}"#
        switch name {
        case "tap", "hold":
            if !rest.matches(point) {
                text = rest.trimmingCharacters(in: CharacterSet(charactersIn: "\"“”"))
                if !text.contains(where: \.isLetter) { return nil }
                return
            }
        case "swipe": guard rest.matches(point + #"\s+"# + point + #"(\s+\d{1,4})?"#) else { return nil }
        case "wait": guard rest.matches(#"\d{1,5}"#) else { return nil }
        case "clear", "enter", "back", "home":
            if !rest.isEmpty { return nil }
            return
        case "type", "open", "say", "ask", "done":
            if rest.isEmpty { return nil }
            text = rest
            return
        default: return nil
        }
        numbers = rest.split { !$0.isNumber }.compactMap { Int($0) }
    }
}

/// "Yes, but change the name" is an answer and not an approval, so only a bare yes counts.
func plainAnswer(_ words: String) -> String {
    let text = words.trimmingCharacters(in: .whitespacesAndNewlines)
    let bare = text.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: ".!,"))
    if bare.matches("(yes|yeah|yep|sure|ok|okay|do it|send it|go ahead)( please)?") { return "Yes" }
    if bare.matches("(no|nope|don['’]t|do not|cancel)( thanks| thank you)?") { return "No" }
    return text
}

extension String {
    /// True if the whole string matches.
    func matches(_ pattern: String) -> Bool {
        range(of: "^(?:\(pattern))$", options: .regularExpression) != nil
    }
}

/// The key and the screen travel to this address, so plain http is only allowed on a private network.
func isSafeServer(_ address: String) -> Bool {
    guard let url = URL(string: address), let host = url.host(), !host.isEmpty else { return false }
    let octet = #"(25[0-5]|2[0-4]\d|1?\d?\d)"#
    let privateHost = #"[a-zA-Z][\w-]*(\.local)?|127(\.O){3}|10(\.O){3}|192\.168(\.O){2}|172\.(1[6-9]|2\d|3[01])(\.O){2}|100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])(\.O){2}"#
        .replacingOccurrences(of: "O", with: octet)
    return url.scheme == "https" || (url.scheme == "http" && host.matches(privateHost))
}
