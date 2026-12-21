import SwiftUI

// MARK: - The single hook on the main screen (MainTabView)
//
// `.letTalkAddOns(showSettings:)` adds:
//   - the product tour overlay (shown once after first sign-in; replay from Settings › Help),
//   - group-call start-up (invite poll + device registration), only when the flag is on.
// With both flags off it adds nothing but an empty overlay.

extension View {
    func letTalkAddOns(showSettings: Binding<Bool>) -> some View {
        modifier(MainScreenAddOns(showSettings: showSettings))
    }
}

private struct MainScreenAddOns: ViewModifier {
    @Binding var showSettings: Bool
    @ObservedObject private var tour = ProductTour.shared
    @ObservedObject private var settings = SettingsManager.shared

    func body(content: Content) -> some View {
        content
            .overlayPreferenceValue(TourTargetKey.self) { anchors in
                if tour.isShowing {
                    ProductTourOverlay(tour: tour, anchors: anchors,
                                       contentDirection: settings.settings.language == "ar" ? .rightToLeft : .leftToRight)
                        .transition(.opacity)
                }
            }
            .onAppear {
                GroupCallCoordinator.shared.startIfNeeded()
                ProductTour.shared.showIfFirstRun()
            }
            .onChange(of: tour.replayRequested) { _, requested in
                guard requested else { return }
                tour.replayRequested = false
                showSettings = false                 // close Settings, then show the tour
                tour.start(after: 0.6)
            }
    }
}

// MARK: - Settings › Help & Legal › "Show me around"

struct TourReplayRow: View {
    var body: some View {
        Button {
            ProductTour.shared.requestReplay()
        } label: {
            Label(L("tour.showMe"), systemImage: "sparkles")
        }
        .accessibilityHint(L("tour.help"))
    }
}
