import SwiftUI

/// The logo, from docs/brand/mark.svg. The dome and the swipe are separate so that they can move on their own.
struct Daybreak: View {
    var steps = 0

    var body: some View {
        GeometryReader { space in
            let unit = min(space.size.width, space.size.height) / 84
            ZStack {
                path(unit, Self.dome).fill(style: FillStyle(eoFill: true)).offset(y: steps.isMultiple(of: 2) ? 0 : -3 * unit)
                path(unit, Self.swipe).fill().rotationEffect(.degrees(steps.isMultiple(of: 2) ? 0 : -5))
            }
            .animation(.spring(duration: 0.5, bounce: 0.5), value: steps)
        }
        .aspectRatio(1, contentMode: .fit)
        .accessibilityHidden(true)
    }

    private func path(_ unit: CGFloat, _ path: Path) -> Path {
        path.applying(CGAffineTransform(scaleX: unit, y: unit).translatedBy(x: -8, y: -6))
    }

    private static let dome = Path { p in
        p.move(to: .init(x: 19, y: 54))
        p.addCurve(to: .init(x: 79, y: 39), control1: .init(x: 16, y: 16), control2: .init(x: 67, y: 4))
        p.addQuadCurve(to: .init(x: 77, y: 43), control: .init(x: 80, y: 42))
        p.addQuadCurve(to: .init(x: 22, y: 57), control: .init(x: 52, y: 56))
        p.addQuadCurve(to: .init(x: 19, y: 54), control: .init(x: 19, y: 57))
        p.addEllipse(in: .init(x: 34.5, y: 35.5, width: 11, height: 11))
        p.addEllipse(in: .init(x: 54.5, y: 30.5, width: 11, height: 11))
    }

    private static let swipe = Path { p in
        p.move(to: .init(x: 15, y: 65))
        p.addQuadCurve(to: .init(x: 85, y: 48), control: .init(x: 50, y: 66))
        p.addCurve(to: .init(x: 88, y: 53), control1: .init(x: 89, y: 46), control2: .init(x: 91, y: 49))
        p.addCurve(to: .init(x: 13, y: 71), control1: .init(x: 71, y: 77), control2: .init(x: 36, y: 90))
        p.addQuadCurve(to: .init(x: 15, y: 65), control: .init(x: 8, y: 65))
    }
}
