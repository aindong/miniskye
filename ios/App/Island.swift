import ActivityKit
import Foundation

/// Keeps the Dynamic Island in step with the runner while other apps are on screen.
@MainActor enum Island {
    /// Left over if the app was closed in the middle of a task.
    static func clear() async {
        for activity in Activity<TaskActivity>.activities { await activity.end(nil, dismissalPolicy: .immediate) }
    }

    /// Call this right after the start request, while the app is still in front: iOS only allows it then.
    /// `quiet` means the app itself asks and reports, because the user is talking to it.
    static func follow(_ task: String, quiet: Bool) {
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        let first = TaskActivity.ContentState(mood: .working, text: "Starting", symbol: "sparkle.magnifyingglass", steps: 0)
        guard let activity = try? Activity.request(attributes: TaskActivity(task: task, started: .now),
                                                   content: .init(state: first, staleDate: nil)) else { return }
        Task {
            var shown = first
            var started = false
            var misses = 0
            let begin = ContinuousClock.now
            while misses < 8 {
                try? await Task.sleep(for: .milliseconds(300))
                // Telling the runner that we are here lets it ask and report through the island.
                guard let state = await RunnerState.send(["action": "state", "island": quiet ? "no" : "yes"]) else { misses += 1; continue }
                misses = 0
                if state.running { started = true } else if !started && begin.duration(to: .now) < .seconds(2) { continue }
                let next = content(state)
                if next != shown {
                    let alert = next.mood == .working || quiet ? nil
                        : AlertConfiguration(title: next.mood == .asking ? "MiniSkye asks" : "MiniSkye is done", body: "\(next.text)", sound: .default)
                    await activity.update(.init(state: next, staleDate: nil), alertConfiguration: shown.mood == next.mood ? nil : alert)
                    shown = next
                }
                if !state.running { break }
            }
            if shown.mood == .done && shown.text != "Stopped." { try? await Task.sleep(for: .seconds(8)) }
            await activity.end(nil, dismissalPolicy: .immediate)
        }
    }

    private static func content(_ state: RunnerState) -> TaskActivity.ContentState {
        if let question = state.question {
            return .init(mood: .asking, text: question, symbol: "questionmark", steps: state.steps)
        }
        guard state.running else { return .init(mood: .done, text: state.status, symbol: "checkmark", steps: state.steps) }
        let symbol = switch state.step {
        case "tap", "hold": "hand.tap.fill"
        case "swipe": "hand.draw.fill"
        case "type", "clear", "enter": "keyboard.fill"
        case "open": "square.grid.2x2.fill"
        case "back": "chevron.backward"
        case "home": "house.fill"
        case "wait": "hourglass"
        default: "eye.fill"
        }
        // Until the model says something, the step itself is the headline.
        let quiet = state.status == "Starting"
        return .init(mood: .working, text: quiet ? state.doing ?? state.status : state.status, doing: quiet ? nil : state.doing,
                     symbol: symbol, steps: state.steps)
    }
}
