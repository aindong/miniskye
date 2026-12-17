import XCTest

/// iOS lets no app see or touch another app. A UI test runner can, so the agent lives in one.
/// run.sh starts it, and it stays up until the Mac or the phone stops it.
@MainActor final class Runner: XCTestCase {
    func testServe() async throws {
        continueAfterFailure = true
        let hands = Hands()
        try await hands.serve()
    }

    /// The Android app runs the same file.
    func testSharedCases() throws {
        let url = try XCTUnwrap(Bundle(for: Runner.self).url(forResource: "cases", withExtension: "json"))
        let cases = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: [[Any]]])
        let commands = try XCTUnwrap(cases["commands"])
        let servers = try XCTUnwrap(cases["servers"])
        XCTAssertFalse(commands.isEmpty || servers.isEmpty)
        for pair in commands {
            let line = pair[0] as! String
            let command = Command(line).map { [$0.name, $0.numbers, $0.text] as NSArray }
            XCTAssertEqual(command, pair[1] as? NSArray, line)
        }
        for pair in try XCTUnwrap(cases["answers"]) { XCTAssertEqual(plainAnswer(pair[0] as! String), pair[1] as! String) }
        for pair in servers { XCTAssertEqual(isSafeServer(pair[0] as! String), pair[1] as! Bool, "\(pair[0])") }
    }
}

// shortcut: iOS has no list of installed apps, so others are found through home screen search. Add bundle ids as needed
private let knownApps = [
    "app store": "com.apple.AppStore", "calculator": "com.apple.calculator", "calendar": "com.apple.mobilecal",
    "camera": "com.apple.camera", "clock": "com.apple.mobiletimer", "contacts": "com.apple.MobileAddressBook",
    "files": "com.apple.DocumentsApp", "health": "com.apple.Health", "mail": "com.apple.mobilemail",
    "maps": "com.apple.Maps", "messages": "com.apple.MobileSMS", "music": "com.apple.Music",
    "notes": "com.apple.mobilenotes", "phone": "com.apple.mobilephone", "photos": "com.apple.mobileslideshow",
    "reminders": "com.apple.reminders", "safari": "com.apple.mobilesafari", "settings": "com.apple.Preferences",
    "shortcuts": "com.apple.shortcuts", "weather": "com.apple.weather",
]

// shortcut: English labels only, add other languages before relying on this outside English
private let risky =
    #"(?i)\b(send|pay|buy|purchase|place order|checkout|transfer|delete|remove|erase|uninstall|post|publish|call|subscribe)\b"#

private struct Element {
    let label: String
    let kind: String
    let frame: CGRect
    let tappable: Bool
}

private extension [Element] {
    /// Small models are better at copying a name than at copying coordinates.
    func named(_ name: String) -> Element? {
        let tappable = filter(\.tappable), name = name.lowercased()
        return tappable.first { $0.label.lowercased() == name || ($0.label + $0.kind).lowercased() == name }
            ?? tappable.filter { $0.label.lowercased().contains(name) }.min { $0.label.count < $1.label.count }
    }

    func at(_ point: CGPoint) -> Element? {
        filter { $0.frame.contains(point) }.min { $0.frame.width * $0.frame.height < $1.frame.width * $1.frame.height }
    }
}

@MainActor private final class Hands: Phone {
    private let app = XCUIApplication()
    private let appID = "dev.miniskye.app"
    private var link: Link!
    private var work: Task<Void, Never>?
    private var answer: CheckedContinuation<String, Error>?

    private var scale: CGFloat = 1
    private var elements: [Element] = []
    private var screen = CGRect.zero
    private var lastThumbnail: [UInt8] = []
    private var lastList = ""
    private var moved = false
    /// The user said yes to a risky question, which covers the next risky tap only.
    private var approved = false

    func serve() async throws {
        link = try Link { request in Task { @MainActor in self.handle(request) } }
        let port = try await link.start()
        link.update { $0.status = "Ready" }
        app.launchEnvironment = ["MINISKYE_PORT": "\(port)", "MINISKYE_TOKEN": link.token]
        // iOS may start the app by itself, without the address, when the last run ended in the middle of a task.
        for _ in 1...3 where !link.hasApp {
            app.launch()
            try await Task.sleep(for: .seconds(2))
        }
        print("MiniSkye runner is ready")
        while true { try await Task.sleep(for: .seconds(60)) }
    }

    private func handle(_ request: Link.Request) {
        switch request.action {
        case "start" where work == nil:
            let server = Server(address: request.server ?? "", key: request.key ?? "", model: request.model ?? "")
            start(request.task ?? "", server)
        case "stop": stop()
        case "answer":
            answer?.resume(returning: plainAnswer(request.text ?? "No"))
            answer = nil
            link.update { $0.question = nil }
        default: break
        }
    }

    private func start(_ task: String, _ server: Server) {
        (approved, lastThumbnail) = (false, [])
        link.update { $0 = .init(running: true, status: "Starting") }
        work = Task {
            var result: String
            do {
                let url = Bundle(for: Runner.self).url(forResource: "prompt", withExtension: "txt")!
                XCUIDevice.shared.press(.home)
                moved = true
                result = try await Agent(phone: self, server: server, prompt: String(contentsOf: url, encoding: .utf8), task: task).run()
                if !link.hasIsland { app.activate() }
            } catch {
                result = Task.isCancelled ? "Stopped." : "Could not go on: \(error.localizedDescription)"
                if !Task.isCancelled && !link.hasIsland { app.activate() }
            }
            work = nil
            link.update { $0 = .init(running: false, status: result) }
        }
    }

    private func stop() {
        work?.cancel()
        answer?.resume(throwing: CancellationError())
        answer = nil
    }

    // MARK: Eyes

    var apps: [String] { knownApps.keys.sorted().map(\.capitalized) }

    func look() async throws -> Screen {
        let (image, thumbnail) = try await settledPicture()
        let front = Touch.frontApp() ?? ""
        if front == appID { // opening MiniSkye is how the user takes the phone back
            work?.cancel()
            try Task.checkCancellation()
        }
        // Claude keeps a picture this size as it is, so the model's pixels are the picture's pixels.
        scale = 1248 / max(image.size.width, image.size.height)
        let size = CGSize(width: (image.size.width * scale).rounded(), height: (image.size.height * scale).rounded())
        screen = CGRect(origin: .zero, size: image.size)
        elements = findElements(in: front)
        let list = elements.filter(\.tappable).prefix(80).map {
            "\(Int($0.frame.midX * scale)),\(Int($0.frame.midY * scale)) \($0.label)\($0.kind)"
        }.joined(separator: "\n")
        let same = list == lastList && isClose(thumbnail, lastThumbnail)
        (lastList, lastThumbnail) = (list, thumbnail)
        let jpeg = draw(image, size).jpegData(compressionQuality: 0.7) ?? Data()
        return Screen(jpeg: jpeg, width: Int(size.width), height: Int(size.height),
                      elements: list, sameAsBefore: same)
    }

    /// Takes pictures until two in a row match, for at most two seconds.
    private func settledPicture() async throws -> (UIImage, [UInt8]) {
        let limit = Date(timeIntervalSinceNow: 2)
        if moved { try await Task.sleep(for: .milliseconds(150)) }
        moved = false
        var last: [UInt8] = []
        while true {
            try Task.checkCancellation()
            let image = XCUIScreen.main.screenshot().image
            let small = thumbnail(image)
            if isClose(small, last) || Date() > limit { return (image, small) }
            last = small
        }
    }

    /// Tiny, gray, and without the status bar, where the clock would always differ.
    private func thumbnail(_ image: UIImage) -> [UInt8] {
        var pixels = [UInt8](repeating: 0, count: 64 * 128)
        pixels.withUnsafeMutableBytes {
            CGContext(data: $0.baseAddress, width: 64, height: 128, bitsPerComponent: 8, bytesPerRow: 64,
                      space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue)?
                .draw(image.cgImage!, in: CGRect(x: 0, y: 0, width: 64, height: 128))
        }
        return Array(pixels.dropFirst(8 * 64))
    }

    /// A blinking cursor changes a few pixels, a moving screen changes many.
    private func isClose(_ a: [UInt8], _ b: [UInt8]) -> Bool {
        a.count == b.count && zip(a, b).count { abs(Int($0) - Int($1)) > 12 } <= 8
    }

    private func draw(_ image: UIImage, _ size: CGSize) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: size, format: format).image { _ in image.draw(in: CGRect(origin: .zero, size: size)) }
    }

    private func findElements(in bundle: String) -> [Element] {
        guard let root = try? XCUIApplication(bundleIdentifier: bundle).snapshot() else { return [] }
        let controls: Set<XCUIElement.ElementType> = [
            .button, .cell, .link, .switch, .textField, .secureTextField, .searchField, .textView, .tab, .slider,
            .segmentedControl, .icon, .menuItem, .toggle, .picker, .pickerWheel, .stepper, .key,
        ]
        var found: [Element] = []
        func label(_ node: XCUIElementSnapshot) -> String {
            if node.elementType == .secureTextField { return "password" }
            if !node.label.isEmpty { return node.label }
            if let hint = node.placeholderValue, !hint.isEmpty { return hint }
            return node.children.map(label).filter { !$0.isEmpty }.joined(separator: ", ")
        }
        func visit(_ node: XCUIElementSnapshot) {
            // A settings row is a switch with the real switch inside. Only the inner one reacts, only the row has a name.
            let inner = [.switch, .toggle].contains(node.elementType) ? node.children.first { $0.elementType == node.elementType } : nil
            let frame = (inner ?? node).frame.intersection(screen)
            let tappable = controls.contains(node.elementType)
            if !frame.isEmpty, tappable || node.elementType == .staticText {
                let text = String(label(node).replacingOccurrences(of: "\n", with: " ").prefix(80))
                let kind = switch node.elementType {
                case .textField, .secureTextField, .searchField, .textView: node.hasFocus ? " [text field, focused]" : " [text field]"
                case .switch, .toggle: node.value as? String == "1" ? " [on]" : " [off]"
                default: node.identifier == "BackButton" ? " [back button]" : ""
                }
                if !(text.isEmpty && kind.isEmpty) && node.elementType != .key {
                    // A row and the button that fills it say the same thing twice.
                    if tappable { found.removeAll { $0.tappable && $0.label == text && $0.kind.isEmpty && $0.frame.intersects(frame) } }
                    found.append(Element(label: text, kind: kind, frame: frame, tappable: tappable))
                }
            }
            if inner == nil { node.children.forEach(visit) }
        }
        visit(root)
        return found
    }

    // MARK: Hands

    func run(_ command: Command) async throws -> String? {
        defer { moved = true }
        var points = stride(from: 0, to: command.numbers.count - 1, by: 2).map {
            CGPoint(x: CGFloat(command.numbers[$0]) / scale, y: CGFloat(command.numbers[$0 + 1]) / scale)
        }
        if ["tap", "hold"].contains(command.name), points.isEmpty {
            guard let named = elements.named(command.text) else { return "nothing in the list is called \(command.text)" }
            points = [CGPoint(x: named.frame.midX, y: named.frame.midY)]
        }
        if points.contains(where: { $0.x >= screen.width || $0.y >= screen.height }) { return "that point is outside the picture" }
        link.update {
            $0.step = command.name
            $0.doing = describe(command, points.first)
            $0.steps += 1
        }
        switch command.name {
        case "tap": return try await tap(points[0])
        case "hold": return send(Touch.from(points[0], to: points[0], hold: 0.8, move: 0))
        case "swipe":
            guard command.numbers.count == 5 else { return send(Touch.from(points[0], to: points[1], hold: 0.05, move: 0.25)) }
            return send(Touch.from(points[0], to: points[1], hold: 0, move: Double(max(40, command.numbers[4])) / 1000))
        case "type": return send(Touch.type(command.text))
        case "clear": return send(Touch.type(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 100)))
        case "enter": return send(Touch.type("\n"))
        case "back": return send(Touch.from(CGPoint(x: 1, y: screen.height / 2), to: CGPoint(x: screen.width * 0.8, y: screen.height / 2), hold: 0, move: 0.25))
        case "home": XCUIDevice.shared.press(.home)
        case "open":
            guard let id = knownApps[command.text.lowercased()] else {
                return "cannot open \(command.text) directly. Go home, swipe down on the middle of the screen, and search for it"
            }
            let target = XCUIApplication(bundleIdentifier: id)
            target.activate()
            if target.state != .runningForeground { return "\(command.text) did not open, it may not be installed" }
        case "wait": try await Task.sleep(for: .milliseconds(min(command.numbers[0], 10_000)))
        default: return "unknown command"
        }
        return nil
    }

    /// Never the typed text: it would show on the Lock Screen.
    private func describe(_ command: Command, _ point: CGPoint?) -> String {
        switch command.name {
        case "tap", "hold": "Tapping \(point.flatMap { elements.at($0)?.label } ?? "the screen")"
        case "swipe": "Swiping"
        case "open": "Opening \(command.text)"
        case "back": "Going back"
        case "home": "Going home"
        case "wait": "Waiting"
        default: "Typing"
        }
    }

    private func send(_ error: Error?) -> String? { error?.localizedDescription }

    /// Earlier lines of the same reply may have moved things, usually by opening the keyboard.
    /// So find what the model saw at this point, and tap it where it is now.
    private func tap(_ point: CGPoint) async throws -> String? {
        if moved { try await Task.sleep(for: .milliseconds(350)) } // the keyboard takes this long to slide in
        let now = findElements(in: Touch.frontApp() ?? "")
        var target = point
        if let seen = elements.at(point), !seen.label.isEmpty {
            let same = now.filter { $0.label == seen.label && $0.tappable == seen.tappable }
            if same.count == 1 {
                target.x += same[0].frame.midX - seen.frame.midX
                target.y += same[0].frame.midY - seen.frame.midY
            }
        }
        // A check in code, so a model that forgets to ask still cannot send, pay or delete on its own.
        if let label = now.at(target)?.label, label.count <= 40, label.range(of: risky, options: .regularExpression) != nil {
            if !approved {
                _ = try await ask("Tap “\(label)”?")
                // Answering covered the app for a while, so find the button again.
                return approved ? try await tap(point) : "the user did not approve that"
            }
            approved = false
        }
        return send(Touch.from(target, to: target, hold: 0.05, move: 0))
    }

    // MARK: Talking to the user

    /// The Dynamic Island can ask when the app is awake. Otherwise, or for a long question, MiniSkye comes to the front.
    func ask(_ question: String) async throws -> String {
        let before = Touch.frontApp() ?? ""
        link.update { $0.question = question }
        let watch = Task {
            while !Task.isCancelled {
                if !link.hasIsland || question.count > 120 { return app.activate() }
                try await Task.sleep(for: .seconds(1))
            }
        }
        defer {
            watch.cancel()
            link.update { $0.question = nil }
        }
        let reply = try await withCheckedThrowingContinuation { answer = $0 }
        approved = reply == "Yes" && question.range(of: risky, options: .regularExpression) != nil
        if Touch.frontApp() != before {
            if before == "com.apple.springboard" { XCUIDevice.shared.press(.home) } else { XCUIApplication(bundleIdentifier: before).activate() }
        } else {
            // The open island covers the top of the app but not the model's picture, and a tap on it would stop the task.
            _ = send(Touch.from(CGPoint(x: screen.midX, y: 110), to: CGPoint(x: screen.midX, y: 5), hold: 0.02, move: 0.1))
        }
        moved = true
        _ = try await settledPicture() // the switch back is animated, and touches during it get lost
        moved = true
        return reply
    }

    func show(_ status: String) { link.update { $0.status = status } }
}
