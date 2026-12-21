import SwiftUI

// MARK: - First-run product tour (coach marks) — docs/ONBOARDING_TOUR_SPEC.md
//
// The industry name is a "product tour" with "coach marks": the screen dims, one real control is
// spotlighted, and a tooltip explains it (Next / Back / Skip).
//
// - Shown once per user on this device, ~0.6 s after the main screen first appears, never on
//   top of a call. Replay: Settings › Help & Legal › "Show me around".
// - Seen-state: UserDefaults "lettalk.tourSeen.v1.<userId>" (no server change).
// - Fails safe: if a target can't be found the card is shown centered; if anything else is
//   missing (no signed-in user, flag off) the tour simply doesn't appear.

/// The controls a tour step can spotlight. Views mark themselves with `.tourTarget(_:)`.
enum TourTarget: String, Hashable {
    case chats, calls, contacts, translator, invite, settings, group
}

extension MainTabView.Tab {
    /// Each tab button marks itself so the tour can spotlight it.
    var tourTarget: TourTarget {
        switch self {
        case .chats: return .chats
        case .calls: return .calls
        case .contacts: return .contacts
        case .translator: return .translator
        }
    }
}

struct TourStep: Equatable {
    let id: String              // "chats", "call", "subtitles", … (string keys in Localizable.strings)
    let target: TourTarget?
    let fallback: TourTarget?

    var title: String { L("tour.\(id).title") }
    var body: String { L("tour.\(id).body") }
}

@MainActor
final class ProductTour: ObservableObject {
    static let shared = ProductTour()

    @Published private(set) var isShowing = false
    @Published private(set) var index = 0
    /// Set by Settings › Help › "Show me around"; the main screen closes Settings and starts it.
    @Published var replayRequested = false

    private var pendingStart: Task<Void, Never>?

    private init() {}

    static var isEnabled: Bool { Config.onboardingTourEnabled }

    /// The 7 steps (the last only when group calls are on), same order on every platform.
    var steps: [TourStep] {
        var list: [TourStep] = [
            TourStep(id: "chats", target: .chats, fallback: nil),
            TourStep(id: "call", target: .calls, fallback: nil),
            TourStep(id: "subtitles", target: nil, fallback: nil),
            TourStep(id: "contacts", target: .contacts, fallback: nil),
            TourStep(id: "invite", target: .invite, fallback: .contacts),
            TourStep(id: "settings", target: .settings, fallback: nil)
        ]
        if GroupCallsFeature.isEnabled {
            list.append(TourStep(id: "group", target: .group, fallback: .contacts))
        }
        return list
    }

    var currentStep: TourStep? {
        let all = steps
        guard !all.isEmpty else { return nil }
        return all[min(max(index, 0), all.count - 1)]
    }

    // MARK: Seen state (per user, this device)

    private static func seenKey(_ userId: String) -> String { "lettalk.tourSeen.v1.\(userId.lowercased())" }

    private func hasSeen(_ userId: String) -> Bool {
        UserDefaults.standard.bool(forKey: Self.seenKey(userId))
    }

    private func markSeen() {
        guard let userId = AuthManager.shared.currentUserId else { return }
        UserDefaults.standard.set(true, forKey: Self.seenKey(userId))
    }

    // MARK: Showing

    /// Main screen appeared: show the tour once for this user.
    func showIfFirstRun() {
        guard Self.isEnabled, !isShowing,
              let userId = AuthManager.shared.currentUserId, !hasSeen(userId) else { return }
        start(after: 0.6)
    }

    /// Settings › Help › "Show me around".
    func requestReplay() {
        guard Self.isEnabled else { return }
        replayRequested = true
    }

    func start(after delay: Double) {
        pendingStart?.cancel()
        pendingStart = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(max(0, delay) * 1_000_000_000))
            guard !Task.isCancelled, let self else { return }
            // Never on top of a call (ringing or active).
            guard !WebRTCCallManager.shared.isBusy, !GroupCallManager.shared.isBusy else { return }
            guard AuthManager.shared.currentUserId != nil, !self.steps.isEmpty else { return }
            self.index = 0
            self.isShowing = true
        }
    }

    func next() {
        if index + 1 >= steps.count {
            finish()
        } else {
            index += 1
        }
    }

    func back() {
        if index > 0 { index -= 1 }
    }

    /// Skip, Got it, or the VoiceOver escape gesture: end and remember it was seen.
    func finish() {
        pendingStart?.cancel()
        isShowing = false
        index = 0
        markSeen()
    }
}

// MARK: - Marking targets

struct TourTargetKey: PreferenceKey {
    static let defaultValue: [TourTarget: Anchor<CGRect>] = [:]

    static func reduce(value: inout [TourTarget: Anchor<CGRect>], nextValue: () -> [TourTarget: Anchor<CGRect>]) {
        value.merge(nextValue()) { first, _ in first }
    }
}

extension View {
    /// Marks this view as the spotlight for a tour step. Has no visual or behavioural effect.
    func tourTarget(_ target: TourTarget) -> some View {
        anchorPreference(key: TourTargetKey.self, value: .bounds) { [target: $0] }
    }
}
