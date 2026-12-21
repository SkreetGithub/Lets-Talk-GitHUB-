import Foundation

// MARK: - Feature flags for group calls and the first-run tour
//
// Everything in the GroupCalls/ and Onboarding/ folders is switched by these two flags.
// They live in this NEW file (an extension of the existing `Config`), so Config.swift is untouched.
//
// - groupCallsEnabled: OFF. Group calls need the database migration
//   (docs/NOT_APPLIED_09_group_calls.sql) and the `send-group-call-push` Edge Function first.
//   While it is false, nothing in GroupCalls/ polls, writes or rings; the only group code that
//   runs is the PushKit safety branch, which reports any stray group push to CallKit and ends it
//   immediately (iOS kills apps that receive a VoIP push and don't report a call).
// - onboardingTourEnabled: ON. The tour is UI only (no network); if anything is missing it simply
//   doesn't show.
extension Config {
    static let groupCallsEnabled = false
    static let onboardingTourEnabled = true
}

enum GroupCallsFeature {
    /// True when this build takes part in group calls.
    static var isEnabled: Bool { Config.groupCallsEnabled }

    /// Max people in a group call, me included (spec §0.3; the database enforces it too).
    static let maxPeople = 4

    /// This install's version, stored in `group_call_devices.app_version`.
    static var appVersion: String {
        let short = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0"
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "0"
        return "ios-\(short)(\(build))"
    }
}
