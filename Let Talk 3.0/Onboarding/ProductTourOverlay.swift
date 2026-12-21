import SwiftUI
import UIKit

// MARK: - Spotlight overlay + tooltip (docs/ONBOARDING_TOUR_SPEC.md "Behaviour")
//
// Dims everything except the target (rounded cut-out + yellow outline). The tooltip sits beside
// the target on the side with more room, with an arrow; a centered card when there's no target.
// Taps on the dimmed area (and on the target) do nothing. Accessibility: the tooltip is a modal
// element, VoiceOver reads "Step 2 of 7, Calls, …" and focus moves to Next on every step;
// the VoiceOver escape gesture skips. Reduced motion: steps switch instantly. Arabic: the
// tooltip's contents are right-to-left (geometry is computed in screen coordinates).

struct ProductTourOverlay: View {
    @ObservedObject var tour: ProductTour
    let anchors: [TourTarget: Anchor<CGRect>]
    /// The app's direction (Arabic = right-to-left), applied to the tooltip's contents.
    let contentDirection: LayoutDirection

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @AccessibilityFocusState private var nextFocused: Bool

    var body: some View {
        GeometryReader { proxy in
            let size = proxy.size
            if let step = tour.currentStep {
                let hole = spotlightRect(for: step, in: proxy)
                ZStack(alignment: .topLeading) {
                    SpotlightShape(hole: hole)
                        .fill(Color.black.opacity(0.62), style: FillStyle(eoFill: true))
                        .contentShape(Rectangle())
                        .onTapGesture {}            // swallow taps: no accidental navigation
                        .accessibilityHidden(true)
                    if let hole {
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .stroke(Color.yellow, lineWidth: 3)
                            .frame(width: hole.width, height: hole.height)
                            .position(x: hole.midX, y: hole.midY)
                            .allowsHitTesting(false)
                            .accessibilityHidden(true)
                    }
                    tooltip(step: step, hole: hole, in: size)
                }
                .animation(reduceMotion ? nil : .easeInOut(duration: 0.25), value: tour.index)
            }
        }
        .ignoresSafeArea()
        .environment(\.layoutDirection, .leftToRight)   // geometry only; contents set their own
        .onAppear { announce() }
        .onChange(of: tour.index) { _, _ in announce() }
    }

    // MARK: Geometry

    private func spotlightRect(for step: TourStep, in proxy: GeometryProxy) -> CGRect? {
        let bounds = CGRect(origin: .zero, size: proxy.size)
        for target in [step.target, step.fallback].compactMap({ $0 }) {
            guard let anchor = anchors[target] else { continue }
            let rect = proxy[anchor]
            // Ignore targets that are off screen (e.g. on another page of the pager) or empty.
            guard rect.width > 1, rect.height > 1, bounds.intersects(rect),
                  bounds.contains(CGPoint(x: rect.midX, y: rect.midY)) else { continue }
            // At least 44 × 44 pt, with a little breathing room.
            let padded = rect.insetBy(dx: -6, dy: -6)
            let width = max(padded.width, 44)
            let height = max(padded.height, 44)
            return CGRect(x: padded.midX - width / 2, y: padded.midY - height / 2, width: width, height: height)
        }
        return nil
    }

    @ViewBuilder
    private func tooltip(step: TourStep, hole: CGRect?, in size: CGSize) -> some View {
        let width = min(340, size.width - 32)
        let card = TourCard(tour: tour, step: step, nextFocused: $nextFocused)
            .environment(\.layoutDirection, contentDirection)
            .frame(width: width)
        if let hole {
            let below = hole.midY < size.height / 2
            let x = min(max(hole.midX, width / 2 + 16), size.width - width / 2 - 16)
            PlacedTooltip(x: x, anchorY: below ? hole.maxY + 4 : hole.minY - 4, below: below, screenHeight: size.height) {
                VStack(spacing: 0) {
                    if below { Arrow(pointsUp: true).fill(Color(.systemBackground)).frame(width: 22, height: 11) }
                    card
                    if !below { Arrow(pointsUp: false).fill(Color(.systemBackground)).frame(width: 22, height: 11) }
                }
            }
        } else {
            card
                .fixedSize(horizontal: false, vertical: true)
                .position(x: size.width / 2, y: size.height / 2)
        }
    }

    // MARK: Accessibility

    private func announce() {
        guard let step = tour.currentStep else { return }
        let counter = String(format: L("tour.counter"), tour.index + 1, tour.steps.count)
        let text = "\(counter), \(step.title), \(step.body)"
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) {
            UIAccessibility.post(notification: .screenChanged, argument: text)
            nextFocused = true
        }
    }
}

/// Places the tooltip so its arrow tip (not its center) sits at the anchor point, kept on screen.
private struct PlacedTooltip<Content: View>: View {
    let x: CGFloat
    let anchorY: CGFloat
    let below: Bool
    let screenHeight: CGFloat
    @ViewBuilder let content: Content
    @State private var height: CGFloat = 0

    private var centerY: CGFloat {
        let wanted = below ? anchorY + height / 2 : anchorY - height / 2
        let low = height / 2 + 16
        let high = screenHeight - height / 2 - 16
        return high > low ? min(max(wanted, low), high) : screenHeight / 2
    }

    var body: some View {
        content
            .fixedSize(horizontal: false, vertical: true)
            .background(GeometryReader { geo in
                Color.clear
                    .onAppear { height = geo.size.height }
                    .onChange(of: geo.size.height) { _, value in height = value }
            })
            .position(x: x, y: centerY)
    }
}

// MARK: - The card

private struct TourCard: View {
    @ObservedObject var tour: ProductTour
    let step: TourStep
    var nextFocused: AccessibilityFocusState<Bool>.Binding

    @Environment(\.layoutDirection) private var direction

    private var isLast: Bool { tour.index + 1 >= tour.steps.count }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(String(format: L("tour.counter"), tour.index + 1, tour.steps.count))
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)
            Text(step.title)
                .font(.headline)
                .foregroundStyle(.primary)
                .accessibilityAddTraits(.isHeader)
            Text(step.body)
                .font(.subheadline)
                .foregroundStyle(.primary)
                .fixedSize(horizontal: false, vertical: true)
            if step.id == "subtitles" {
                sampleSubtitle
            }
            dots
            HStack(spacing: 10) {
                Button(L("tour.skip")) { tour.finish() }
                    .foregroundStyle(.secondary)
                    .frame(minHeight: 44)
                    .keyboardShortcut(.cancelAction)
                Spacer(minLength: 0)
                if tour.index > 0 {
                    Button(L("tour.back")) { tour.back() }
                        .frame(minHeight: 44)
                        .keyboardShortcut(direction == .rightToLeft ? .rightArrow : .leftArrow, modifiers: [])
                }
                Button(isLast ? L("tour.done") : L("tour.next")) { tour.next() }
                    .buttonStyle(.borderedProminent)
                    .frame(minHeight: 44)
                    .keyboardShortcut(.defaultAction)
                    .accessibilityFocused(nextFocused)
            }
        }
        .padding(16)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(Color(.systemBackground))
                .shadow(color: .black.opacity(0.25), radius: 12, x: 0, y: 6)
        )
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(.isModal)
        .accessibilityAction(.escape) { tour.finish() }
    }

    private var dots: some View {
        HStack(spacing: 6) {
            ForEach(0..<tour.steps.count, id: \.self) { i in
                Circle()
                    .fill(i == tour.index ? Color.accentColor : Color.secondary.opacity(0.35))
                    .frame(width: 7, height: 7)
            }
        }
        .accessibilityHidden(true)
    }

    /// Step 3 has no target: a small sample of a live subtitle instead.
    private var sampleSubtitle: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(verbatim: "¿Dónde nos vemos?")
                .font(.footnote)
                .foregroundStyle(.secondary)
            Text(verbatim: "→ Where should we meet?")
                .font(.callout.weight(.semibold))
                .foregroundStyle(.primary)
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.secondary.opacity(0.12), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityElement(children: .combine)
    }
}

// MARK: - Shapes

/// The whole screen minus a rounded hole (filled with the even-odd rule).
private struct SpotlightShape: Shape {
    let hole: CGRect?

    func path(in rect: CGRect) -> Path {
        var path = Path(rect)
        if let hole {
            path.addRoundedRect(in: hole, cornerSize: CGSize(width: 14, height: 14), style: .continuous)
        }
        return path
    }
}

private struct Arrow: Shape {
    let pointsUp: Bool

    func path(in rect: CGRect) -> Path {
        var path = Path()
        if pointsUp {
            path.move(to: CGPoint(x: rect.midX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
            path.addLine(to: CGPoint(x: rect.minX, y: rect.maxY))
        } else {
            path.move(to: CGPoint(x: rect.minX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.midX, y: rect.maxY))
        }
        path.closeSubpath()
        return path
    }
}
