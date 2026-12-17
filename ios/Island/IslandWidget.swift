import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

private let mint = Color(red: 0x87 / 255, green: 0xF5 / 255, blue: 0xD4 / 255)
private let ink = Color(red: 0x10 / 255, green: 0x19 / 255, blue: 0x31 / 255)

@main struct IslandWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: TaskActivity.self) { context in
            VStack(spacing: 12) {
                HStack(spacing: 10) {
                    Daybreak(steps: context.state.steps).frame(width: 30).foregroundStyle(mint)
                    Text("MiniSkye").font(.headline)
                    Spacer()
                    Trailing(context: context)
                }
                Details(state: context.state)
            }
            .foregroundStyle(.white)
            .padding(16)
            .activityBackgroundTint(ink)
            .activitySystemActionForegroundColor(mint)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Daybreak(steps: context.state.steps).frame(width: 36, height: 32).foregroundStyle(mint).padding(.leading, 4)
                }
                DynamicIslandExpandedRegion(.trailing) { Trailing(context: context).frame(height: 32).padding(.trailing, 6) }
                DynamicIslandExpandedRegion(.bottom) { Details(state: context.state).padding(.horizontal, 4) }
            } compactLeading: {
                Daybreak(steps: context.state.steps).frame(width: 24).foregroundStyle(mint).padding(.leading, 2)
            } compactTrailing: {
                Step(state: context.state).frame(width: 24)
            } minimal: {
                Step(state: context.state)
            }
            .keylineTint(mint)
        }
    }
}

/// What the agent is doing right now, as one symbol.
private struct Step: View {
    let state: TaskActivity.ContentState

    var body: some View {
        Image(systemName: state.symbol)
            .font(.system(size: 15, weight: .bold))
            .contentTransition(.symbolEffect(.replace))
            .foregroundStyle(state.mood == .working ? .white : mint)
            .accessibilityLabel(state.doing ?? state.text)
    }
}

/// Time while it works, otherwise what it wants.
private struct Trailing: View {
    let context: ActivityViewContext<TaskActivity>

    var body: some View {
        switch context.state.mood {
        case .working:
            Text(context.attributes.started, style: .timer)
                .font(.subheadline.weight(.semibold)).monospacedDigit().multilineTextAlignment(.trailing)
                .frame(maxWidth: 56).foregroundStyle(.white.opacity(0.7))
        case .asking: Label("Your turn", systemImage: "questionmark").font(.subheadline.weight(.semibold)).foregroundStyle(mint)
        case .done: Label("Done", systemImage: "checkmark").font(.subheadline.weight(.semibold)).foregroundStyle(mint)
        }
    }
}

private struct Details: View {
    let state: TaskActivity.ContentState

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            // Nobody should say yes to a question that is cut short.
            Text(state.text).font(state.mood == .asking ? .subheadline.weight(.semibold) : .headline)
                .lineLimit(state.mood == .working ? 2 : 4).fixedSize(horizontal: false, vertical: true)
                .contentTransition(.opacity).frame(maxWidth: .infinity, alignment: .leading)
            switch state.mood {
            case .working:
                HStack {
                    Label { Text(state.doing ?? "Looking at the screen").lineLimit(1) } icon: { Step(state: state).frame(width: 22) }
                        .font(.subheadline).foregroundStyle(.white.opacity(0.7)).contentTransition(.opacity)
                    Spacer()
                    Button("Stop", intent: StopIntent()).buttonStyle(Pill(fill: .white.opacity(0.18), text: .white))
                }
            case .asking:
                HStack(spacing: 10) {
                    Button("No", intent: AnswerIntent("No")).buttonStyle(Pill(fill: .white.opacity(0.18), text: .white, wide: true))
                    Button("Yes", intent: AnswerIntent("Yes")).buttonStyle(Pill(fill: mint, text: ink, wide: true))
                }
            case .done: EmptyView()
            }
        }
    }
}

private struct Pill: ButtonStyle {
    let fill, text: Color
    var wide = false

    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.subheadline.weight(.bold)).foregroundStyle(text)
            .padding(.horizontal, 20).frame(maxWidth: wide ? .infinity : nil, minHeight: 44)
            .background(fill, in: .capsule).opacity(configuration.isPressed ? 0.6 : 1)
    }
}
