import SwiftUI

// MARK: - Entry points (spec §8): "New group call" in Contacts, "Add person" in a 1-on-1 call
//
// Both are single views that the existing screens place behind `GroupCallsFeature.isEnabled`,
// so with the flag off nothing here is ever created.

/// Contacts toolbar button: pick up to 3 people and start a group call.
struct NewGroupCallButton: View {
    @State private var showPicker = false
    @State private var errorText: String?

    var body: some View {
        Button {
            showPicker = true
        } label: {
            Image(systemName: "person.3.fill")
        }
        .accessibilityLabel(L("group.newGroupCall"))
        .tourTarget(.group)
        .sheet(isPresented: $showPicker) {
            GroupPeoplePicker(title: L("group.newGroupCall"),
                              limit: GroupCallsFeature.maxPeople - 1,
                              excluded: [],
                              showsKindChoice: true) { ids, isVideo in
                do {
                    try await GroupCallCoordinator.shared.startNewGroupCall(with: ids, isVideo: isVideo)
                } catch {
                    errorText = GroupCallError.from(error).localizedDescription
                }
            }
        }
        .alert(L("group.title"), isPresented: Binding(get: { errorText != nil }, set: { if !$0 { errorText = nil } })) {
            Button(L("group.ok"), role: .cancel) { errorText = nil }
        } message: {
            Text(errorText ?? "")
        }
    }
}

/// A button for the 1-on-1 call screen's control row: add a third (or fourth) person.
struct AddPersonCallButton: View {
    @State private var showPicker = false
    @State private var errorText: String?
    @State private var isAdding = false

    var body: some View {
        Button {
            Haptics.tap()
            showPicker = true
        } label: {
            ZStack {
                if isAdding {
                    ProgressView().tint(.white)
                } else {
                    Image(systemName: "person.badge.plus")
                        .font(.system(size: 24, weight: .medium))
                        .foregroundColor(.white)
                }
            }
            .frame(width: 60, height: 60)
            .background(Circle().fill(Color.white.opacity(0.2)))
        }
        .disabled(isAdding)
        .accessibilityLabel(L("group.addPerson"))
        .sheet(isPresented: $showPicker) {
            GroupPeoplePicker(title: L("group.addPerson"),
                              limit: 1,
                              excluded: Set([GroupCallCoordinator.shared.oneToOnePartner].compactMap { $0 }),
                              showsKindChoice: false) { ids, _ in
                guard let id = ids.first else { return }
                isAdding = true
                defer { isAdding = false }
                do {
                    try await GroupCallCoordinator.shared.addPersonToOneToOneCall(id)
                } catch {
                    let friendly = GroupCallError.from(error)
                    if case .server = friendly {
                        errorText = L("group.error.addFailed")
                    } else {
                        errorText = friendly.localizedDescription
                    }
                }
            }
        }
        .alert(L("group.title"), isPresented: Binding(get: { errorText != nil }, set: { if !$0 { errorText = nil } })) {
            Button(L("group.ok"), role: .cancel) { errorText = nil }
        } message: {
            Text(errorText ?? "")
        }
    }
}

// MARK: - People picker

/// Picks 1…`limit` Let Talk contacts. Contacts without a known account id are resolved by phone
/// number when confirmed (the same lookup 1-on-1 calls use).
struct GroupPeoplePicker: View {
    let title: String
    let limit: Int
    let excluded: Set<String>
    let showsKindChoice: Bool
    let onConfirm: ([String], Bool) async -> Void

    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var contactManager = ContactManager.shared
    @State private var selected: [String] = []        // contact ids, in tap order
    @State private var search = ""
    @State private var isVideo = true
    @State private var isWorking = false
    @State private var errorText: String?

    init(title: String, limit: Int, excluded: Set<String>, showsKindChoice: Bool,
         onConfirm: @escaping ([String], Bool) async -> Void) {
        self.title = title
        self.limit = max(1, limit)
        self.excluded = Set(excluded.map { $0.lowercased() })
        self.showsKindChoice = showsKindChoice
        self.onConfirm = onConfirm
    }

    private var contacts: [Contact] {
        let all = contactManager.contacts.filter { contact in
            guard let id = Self.knownUserId(contact) else { return true }
            return !excluded.contains(id)
        }
        guard !search.isEmpty else { return all }
        return all.filter { $0.name.localizedCaseInsensitiveContains(search) || $0.phone.localizedCaseInsensitiveContains(search) }
    }

    var body: some View {
        NavigationStack {
            List {
                if showsKindChoice {
                    Section {
                        Picker(L("group.callType"), selection: $isVideo) {
                            Text(L("group.videoCall")).tag(true)
                            Text(L("group.voiceCall")).tag(false)
                        }
                        .pickerStyle(.segmented)
                    }
                }
                Section {
                    ForEach(contacts) { contact in
                        Button {
                            toggle(contact)
                        } label: {
                            HStack {
                                Text(contact.name).foregroundStyle(.primary)
                                Spacer()
                                Image(systemName: selected.contains(contact.id) ? "checkmark.circle.fill" : "circle")
                                    .foregroundStyle(selected.contains(contact.id) ? Color.accentColor : Color.secondary)
                            }
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .accessibilityAddTraits(selected.contains(contact.id) ? .isSelected : [])
                    }
                } footer: {
                    Text(String(format: L("group.pickUpTo"), limit))
                }
                if let errorText {
                    Section { Text(errorText).foregroundColor(.red) }
                }
            }
            .searchable(text: $search)
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(L("group.cancel")) { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if isWorking {
                        ProgressView()
                    } else {
                        Button(L("group.call")) { confirm() }
                            .disabled(selected.isEmpty)
                    }
                }
            }
            .task {
                if contactManager.contacts.isEmpty { await contactManager.loadContacts() }
            }
        }
    }

    private func toggle(_ contact: Contact) {
        if let index = selected.firstIndex(of: contact.id) {
            selected.remove(at: index)
        } else if limit == 1 {
            selected = [contact.id]
        } else if selected.count < limit {
            selected.append(contact.id)
        }
    }

    private func confirm() {
        let chosen = contactManager.contacts.filter { selected.contains($0.id) }
        isWorking = true
        errorText = nil
        Task {
            var ids: [String] = []
            for contact in chosen {
                if let id = await Self.resolveUserId(contact) {
                    ids.append(id)
                } else {
                    errorText = CallError.notOnLetTalk(contact.name).localizedDescription
                    isWorking = false
                    return
                }
            }
            dismiss()
            await onConfirm(Array(Set(ids)), isVideo)
            isWorking = false
        }
    }

    /// The account id when it's known without a network lookup (same rules as CallCoordinator).
    static func knownUserId(_ contact: Contact) -> String? {
        if let userId = contact.userId, !userId.isEmpty { return userId.lowercased() }
        if contact.phone.filter(\.isNumber).count < 7, UUID(uuidString: contact.id) != nil { return contact.id.lowercased() }
        return nil
    }

    static func resolveUserId(_ contact: Contact) async -> String? {
        if let known = knownUserId(contact) { return known }
        if contact.phone.filter(\.isNumber).count >= 7,
           let found = try? await DatabaseManager.shared.findUserId(byPhone: contact.phone) {
            return found.lowercased()
        }
        if UUID(uuidString: contact.id) != nil { return contact.id.lowercased() }
        return nil
    }
}
