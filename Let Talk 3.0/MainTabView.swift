import SwiftUI
import AVFoundation

struct MainTabView: View {
    @EnvironmentObject var authManager: AuthManager
    @EnvironmentObject var notificationManager: NotificationManager
    @EnvironmentObject var settingsManager: SettingsManager
    @StateObject private var tabViewModel = MainTabViewModel()
    // Owns the call screen for every outgoing and incoming call (and starts call polling).
    // The call screen lives in its own window (see CallCoordinator), above sheets.
    @StateObject private var callCoordinator = CallCoordinator.shared
    @State private var selectedTab = Tab.contacts
    @State private var showNewChat = false
    @State private var showSettings = false
    @State private var showProfile = false
    @State private var showNotifications = false
    @State private var showSearch = false
    @State private var searchText = ""
    @State private var isTabBarVisible = true
    @State private var lastSelectedTab: Tab = .contacts
    
    enum Tab: CaseIterable, Hashable {
        case chats
        case calls
        case contacts
        case translator
        
        var title: String {
            switch self {
            case .chats: return "Chats"
            case .calls: return "Calls"
            case .contacts: return "Contacts"
            case .translator: return "Translator"
            }
        }
        
        var icon: String {
            switch self {
            case .chats: return "message.fill"
            case .calls: return "phone.fill"
            case .contacts: return "person.2.fill"
            case .translator: return "text.bubble.fill"
            }
        }
        
        var color: Color {
            switch self {
            case .chats: return .blue
            case .calls: return .green
            case .contacts: return .orange
            case .translator: return .purple
            }
        }
    }
    
    /// The page the pager is showing. Kept in step with `selectedTab` (tab bar taps scroll the
    /// pager; swipes update the tab bar).
    @State private var pagerPosition: Tab?
    
    var body: some View {
        ZStack(alignment: .bottom) {
            // Swipe between the four tabs with a native paging scroll view (the same UIScrollView
            // paging iOS uses everywhere): it follows the finger 1:1, settles with the system
            // spring, and can't get stuck half-way. Every page owns its navigation bar, so the
            // pager's size never changes mid-swipe (the old shared bar appearing/disappearing
            // on the Translator page re-laid out the pager while it was moving).
            ScrollView(.horizontal) {
                HStack(spacing: 0) {
                    ForEach(Tab.allCases, id: \.self) { tab in
                        page(for: tab)
                            .containerRelativeFrame(.horizontal)
                            .id(tab)
                    }
                }
                .scrollTargetLayout()
            }
            .scrollTargetBehavior(.paging)
            .scrollPosition(id: $pagerPosition)
            .scrollIndicators(.hidden)
            .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
            .onChange(of: pagerPosition) { _, page in
                // Swiped to a new page: highlight its tab.
                if let page, page != selectedTab { selectedTab = page }
            }
            // A tapped notification opens its chat: bring the Chats tab forward first.
            .onReceive(NotificationManager.shared.$pendingChatId) { chatId in
                if chatId != nil, selectedTab != .chats { selectedTab = .chats }
            }
            .onChange(of: selectedTab) { _, newTab in
                // Tapped a tab: slide the pager there.
                if pagerPosition != newTab {
                    withAnimation(.snappy(duration: 0.3)) { pagerPosition = newTab }
                }
                handleTabChange(newTab)
            }
            
            // Custom Tab Bar
            if isTabBarVisible {
                CustomTabBar(
                    selectedTab: $selectedTab,
                    showSettings: $showSettings,
                    showProfile: $showProfile,
                    showNotifications: $showNotifications
                )
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .tint(settingsManager.settings.theme.accent)
        .onAppear {
            settingsManager.applyTheme(settingsManager.settings.theme)
            tabViewModel.setupUserPresence()
            setupInitialState()
        }
        .onDisappear {
            tabViewModel.cleanupUserPresence()
        }
        .letTalkAddOns(showSettings: $showSettings)   // product tour + group calls (Onboarding/, GroupCalls/)
        .sheet(isPresented: $showNewChat) {
            NewChatView()
                .environmentObject(authManager)
                .environmentObject(settingsManager)
        }
        .sheet(isPresented: $showSettings) {
            UnifiedSettingsView(translationViewModel: UnifiedTranslationViewModel())
                .environmentObject(settingsManager)
                .environmentObject(authManager)
        }
        .sheet(isPresented: $showProfile) {
            ProfileEditorView()
                .environmentObject(authManager)
        }
        .sheet(isPresented: $showNotifications) {
            NotificationSettingsView()
                .environmentObject(settingsManager)
        }
    }
    
    // MARK: - Pages
    @ViewBuilder
    private func page(for tab: Tab) -> some View {
        switch tab {
        case .chats:
            ComprehensiveChatsView(showNewChat: $showNewChat)
                .environmentObject(settingsManager)
                .environmentObject(authManager)
        case .calls:
            CallsView(isActive: selectedTab == .calls)
                .environmentObject(settingsManager)
                .environmentObject(authManager)
        case .contacts:
            ContactsView()
                .environmentObject(settingsManager)
                .environmentObject(authManager)
        case .translator:
            // Its own bar, like the other three tabs.
            NavigationStack {
                ProfessionalTranslatorView()
                    .navigationTitle(Tab.translator.title)
                    .navigationBarTitleDisplayMode(.inline)
            }
            .environmentObject(settingsManager)
            .environmentObject(authManager)
        }
    }
    
    // MARK: - Helper Methods
    private func setupInitialState() {
        // Reopen on the last tab used.
        if let lastTab = UserDefaults.standard.string(forKey: "lastSelectedTab"),
           let tab = Tab.allCases.first(where: { $0.title == lastTab }) {
            selectedTab = tab
        }
        pagerPosition = selectedTab   // jump there without animating across the other pages
    }
    
    private func handleTabChange(_ newTab: Tab) {
        // Save the last selected tab
        UserDefaults.standard.set(newTab.title, forKey: "lastSelectedTab")
        lastSelectedTab = newTab
        
        // A keyboard opened on one tab must not stay up on the next one.
        KeyboardDismisser.dismiss()
        
        // Add haptic feedback
        let impactFeedback = UIImpactFeedbackGenerator(style: .light)
        impactFeedback.impactOccurred()
        
        // Handle tab-specific logic
        switch newTab {
        case .chats:
            // Refresh chats if needed
            break
        case .calls:
            // Refresh calls if needed
            break
        case .contacts:
            // Refresh contacts if needed
            break
        case .translator:
            // Initialize translator if needed
            break
        }
    }
    
}

struct CustomTabBar: View {
    @Binding var selectedTab: MainTabView.Tab
    @Binding var showSettings: Bool
    @Binding var showProfile: Bool
    @Binding var showNotifications: Bool
    @Namespace private var namespace
    @State private var showQuickActions = false
    
    var body: some View {
        VStack(spacing: 8) {
            // (The row of page-indicator dots that sat above the tab bar was removed: the
            // highlighted tab button already shows which page you're on.)
            
            // Tab Buttons
            HStack(spacing: 0) {
                ForEach(MainTabView.Tab.allCases, id: \.title) { tab in
                    TabButton(tab: tab,
                             selectedTab: $selectedTab,
                             namespace: namespace)
                    .tourTarget(tab.tourTarget)
                }
                
                // Quick Actions Button
                Button(action: { 
                    withAnimation(.spring(response: 0.3, dampingFraction: 0.7)) {
                        showQuickActions.toggle()
                    }
                }) {
                    VStack(spacing: 4) {
                        Image(systemName: showQuickActions ? "xmark" : "ellipsis")
                            .font(.system(size: 18, weight: .medium))
                            .rotationEffect(.degrees(showQuickActions ? 45 : 0))
                            .animation(.easeInOut(duration: 0.2), value: showQuickActions)
                        
                        Text("More")
                            .font(.system(size: 10, weight: .medium))
                    }
                    .foregroundColor(.gray)
                    .frame(maxWidth: .infinity)
                    .frame(height: 50)
                }
                .buttonStyle(PlainButtonStyle())
                .tourTarget(.settings)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .background(
                RoundedRectangle(cornerRadius: 25)
                    .fill(Color(.systemBackground))
                    .shadow(color: .black.opacity(0.1), radius: 10, x: 0, y: -2)
                    .overlay(
                        RoundedRectangle(cornerRadius: 25)
                            .stroke(Color.gray.opacity(0.2), lineWidth: 0.5)
                    )
            )
            .padding(.horizontal, 20)
            .padding(.bottom, 8)
            
            // Quick Actions Menu
            if showQuickActions {
                QuickActionsMenu(
                    showSettings: $showSettings,
                    showProfile: $showProfile,
                    showNotifications: $showNotifications,
                    showQuickActions: $showQuickActions
                )
                .transition(.scale.combined(with: .opacity))
            }
        }
    }
}

struct TabButton: View {
    let tab: MainTabView.Tab
    @Binding var selectedTab: MainTabView.Tab
    var namespace: Namespace.ID
    /// Bumped each time this tab becomes the selected one, which bounces its icon.
    @State private var bounceCount = 0
    @ObservedObject private var settings = SettingsManager.shared

    /// Color themes (Ocean, Sunset…) color every tab with the theme; Light/Dark/System keep
    /// each tab's own color.
    private var tint: Color {
        settings.settings.theme.isGradient ? settings.settings.theme.accent : tab.color
    }
    
    var body: some View {
        Button(action: { 
            withAnimation(.spring(response: 0.3, dampingFraction: 0.7)) { 
                selectedTab = tab 
            } 
        }) {
            VStack(spacing: 4) {
                Image(systemName: tab.icon)
                    .font(.system(size: 18, weight: .medium))
                    .symbolEffect(.bounce, value: bounceCount)
                
                Text(LocalizedStringKey(tab.title))
                    .font(.system(size: 10, weight: .medium))
            }
            .foregroundColor(selectedTab == tab ? .white : .gray)
            .frame(maxWidth: .infinity)
            .frame(height: 50)
            .background(
                ZStack {
                    if selectedTab == tab {
                        RoundedRectangle(cornerRadius: 20)
                            .fill(
                                LinearGradient(
                                    gradient: Gradient(colors: [tint, tint.opacity(0.8)]),
                                    startPoint: .leading,
                                    endPoint: .trailing
                                )
                            )
                            .matchedGeometryEffect(id: "tab", in: namespace)
                            .shadow(color: tint.opacity(0.3), radius: 8, x: 0, y: 4)
                    }
                }
            )
        }
        .buttonStyle(PressableStyle())
        .onChange(of: selectedTab) { _, newTab in
            if newTab == tab { bounceCount += 1 }
        }
    }
}

struct QuickActionsMenu: View {
    @Binding var showSettings: Bool
    @Binding var showProfile: Bool
    @Binding var showNotifications: Bool
    @Binding var showQuickActions: Bool
    
    var body: some View {
        HStack(spacing: 20) {
            // Settings Button
            QuickActionButton(
                icon: "gearshape.fill",
                title: "Settings",
                color: .blue
            ) {
                showSettings = true
                showQuickActions = false
            }
            
            // Profile Button
            QuickActionButton(
                icon: "person.circle.fill",
                title: "Profile",
                color: .green
            ) {
                showProfile = true
                showQuickActions = false
            }
            
            // Notifications Button
            QuickActionButton(
                icon: "bell.fill",
                title: "Notifications",
                color: .orange
            ) {
                showNotifications = true
                showQuickActions = false
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .background(
            RoundedRectangle(cornerRadius: 20)
                .fill(Color(.systemBackground))
                .shadow(color: .black.opacity(0.1), radius: 8, x: 0, y: 4)
                .overlay(
                    RoundedRectangle(cornerRadius: 20)
                        .stroke(Color.gray.opacity(0.2), lineWidth: 0.5)
                )
        )
        .padding(.horizontal, 20)
        .padding(.bottom, 8)
    }
}

struct QuickActionButton: View {
    let icon: String
    let title: String
    let color: Color
    let action: () -> Void
    
    var body: some View {
        Button(action: action) {
            VStack(spacing: 6) {
                Image(systemName: icon)
                    .font(.system(size: 20, weight: .medium))
                    .foregroundColor(color)
                
                Text(LocalizedStringKey(title))
                    .font(.system(size: 10, weight: .medium))
                    .foregroundColor(.primary)
            }
            .frame(maxWidth: .infinity)
            .frame(height: 60)
            .background(
                RoundedRectangle(cornerRadius: 12)
                    .fill(color.opacity(0.1))
            )
        }
        .buttonStyle(PlainButtonStyle())
    }
}

class MainTabViewModel: ObservableObject {
    private var presenceTimer: Timer?
    
    func setupUserPresence() {
        // Update user's online status
        AuthManager.shared.updateOnlineStatus(isOnline: true)
        
        // Set up periodic presence updates
        presenceTimer = Timer.scheduledTimer(withTimeInterval: 300, repeats: true) { [weak self] _ in
            self?.updatePresence()
        }
        
        // Start listening for incoming calls (Supabase-backed signaling)
        SupabaseSignalingService.shared.startListeningForIncomingCalls()
    }
    
    func cleanupUserPresence() {
        presenceTimer?.invalidate()
        presenceTimer = nil
        AuthManager.shared.updateOnlineStatus(isOnline: false)
    }
    
    private func updatePresence() {
        AuthManager.shared.updateOnlineStatus(isOnline: true)
    }
    
    deinit {
        cleanupUserPresence()
    }
}

// MARK: - Settings View
struct SettingsView: View {
    @Environment(\.presentationMode) var presentationMode
    @EnvironmentObject var authManager: AuthManager
    @StateObject private var settingsManager = SettingsManager.shared
    @State private var showProfileEditor = false
    @State private var showPhoneGenerator = false
    @State private var showLanguageSettings = false
    @State private var showThemeSettings = false
    
    private var phoneGeneratorButton: some View {
        Button(action: { showPhoneGenerator = true }) {
            HStack {
                Image(systemName: "phone.circle.fill")
                    .foregroundColor(.green)
                Text("Phone Number Generator")
                Spacer()
                Image(systemName: "chevron.right")
                    .foregroundColor(.gray)
            }
        }
        .buttonStyle(PlainButtonStyle())
    }
    
    private var languageSettingsButton: some View {
        Button(action: { showLanguageSettings = true }) {
            HStack {
                Image(systemName: "globe")
                    .foregroundColor(.blue)
                Text("Language Preferences")
                Spacer()
                Text(settingsManager.settings.language)
                    .foregroundColor(.secondary)
                Image(systemName: "chevron.right")
                    .foregroundColor(.gray)
            }
        }
        .buttonStyle(PlainButtonStyle())
    }
    
    var body: some View {
        NavigationView {
            List {
                // Profile Section
                Section("Profile") {
                    Button(action: { showProfileEditor = true }) {
                        HStack {
                            Image(systemName: "person.circle.fill")
                                .foregroundColor(.blue)
                                .font(.title2)
                            VStack(alignment: .leading) {
                                Text("Profile")
                                    .font(.headline)
                                Text("Edit your profile information")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                            }
                            Spacer()
                            Image(systemName: "chevron.right")
                                .foregroundColor(.gray)
                        }
                    }
                    .buttonStyle(PlainButtonStyle())
                }
                
                // Communication Section
                Section("Communication") {
                    phoneGeneratorButton
                    languageSettingsButton
                }
                
                // Appearance Section
                Section("Appearance") {
                    Button(action: { showThemeSettings = true }) {
                        HStack {
                            Image(systemName: "paintbrush.fill")
                                .foregroundColor(.purple)
                            Text("Theme")
                            Spacer()
                            Text(settingsManager.settings.theme.rawValue.capitalized)
                                .foregroundColor(.secondary)
                            Image(systemName: "chevron.right")
                                .foregroundColor(.gray)
                        }
                    }
                    .buttonStyle(PlainButtonStyle())
                }
                
                // Notifications Section
                Section("Notifications") {
                    HStack {
                        Image(systemName: "bell.fill")
                            .foregroundColor(.orange)
                        Text("Push Notifications")
                        Spacer()
                        Toggle("", isOn: $settingsManager.settings.notifications.push)
                    }
                    
                    HStack {
                        Image(systemName: "message.fill")
                            .foregroundColor(.blue)
                        Text("Message Notifications")
                        Spacer()
                        Toggle("", isOn: $settingsManager.settings.notifications.messages)
                    }
                    
                    HStack {
                        Image(systemName: "phone.fill")
                            .foregroundColor(.green)
                        Text("Call Notifications")
                        Spacer()
                        Toggle("", isOn: $settingsManager.settings.notifications.calls)
                    }
                }
                
                // Account Section
                Section {
                    Button("Sign Out") {
                        Task {
                            do {
                                // Brute force sign out - ensure it works
                                try await authManager.signOut()
                                
                                // Force dismiss the settings view immediately
                                await MainActor.run {
                                    presentationMode.wrappedValue.dismiss()
                                }
                                
                                // Additional safety: Force navigation after a short delay
                                try await Task.sleep(nanoseconds: 200_000_000) // 0.2 seconds
                                
                                // Ensure the main app navigation is triggered
                                await MainActor.run {
                                    // Force a UI update to ensure navigation happens
                                    if !authManager.isAuthenticated {
                                        debugLog("User signed out - AuthView should be showing now")
                                        // Navigation should already be handled by the main app
                                        // but this ensures it happens
                                    }
                                }
                                
                            } catch {
                                // Even if there's an error, force dismiss and sign out
                                debugLog("Sign out error: \(error)")
                                await MainActor.run {
                                    presentationMode.wrappedValue.dismiss()
                                }
                            }
                        }
                    }
                    .foregroundColor(.red)
                }
            }
            .navigationTitle("Settings")
            .navigationBarItems(trailing: Button("Done") {
                presentationMode.wrappedValue.dismiss()
            })
        }
        .sheet(isPresented: $showProfileEditor) {
            ProfileEditorView()
        }
        .sheet(isPresented: $showPhoneGenerator) {
            PhoneGeneratorView()
        }
        .sheet(isPresented: $showLanguageSettings) {
            // Language settings will be handled in the main settings view
            EmptyView()
        }
        .sheet(isPresented: $showThemeSettings) {
            ThemeSettingsView()
        }
        .onChange(of: authManager.isAuthenticated) { oldValue, isAuthenticated in
            if !isAuthenticated {
                // Automatically dismiss settings when user is signed out
                presentationMode.wrappedValue.dismiss()
            }
        }
    }
}

//NewChatView is defined in NewChatView.swift

class NewChatViewModel: ObservableObject {
    @Published var contacts: [Contact] = []
    @Published var isLoading = false
    
    private let databaseManager = DatabaseManager.shared
    
    func loadContacts() {
        isLoading = true
        Task {
            do {
                contacts = try await databaseManager.fetchContacts()
                isLoading = false
            } catch {
                isLoading = false
            }
        }
    }
    
    func startChat(with contact: Contact) {
        Task {
            do {
                try await databaseManager.createOrUpdateChat(
                    senderId: AuthManager.shared.currentUserId ?? "",
                    receiverId: contact.id
                )
            } catch {
                // Handle error
            }
        }
    }
}

// MARK: - Settings Sub-Views

struct TranslationToggleRow: View {
    let title: String
    @Binding var isOn: Bool
    
    var body: some View {
        HStack {
            Text(title)
            Spacer()
            Toggle("", isOn: $isOn)
        }
    }
}

struct MainTabView_Previews: PreviewProvider {
    static var previews: some View {
        MainTabView()
            .environmentObject(AuthManager.shared)
            .environmentObject(NotificationManager.shared)
    }
}

// MARK: - Missing Views

struct ProfileEditorView: View {
    @Environment(\.dismiss) var dismiss
    @EnvironmentObject var authManager: AuthManager
    @State private var name: String = ""
    @State private var phone: String = ""
    @State private var email: String = ""
    @State private var isLoading = false
    @State private var showAlert = false
    @State private var alertMessage = ""
    @State private var showVoiceSettings = false
    // Profile photo
    @State private var showPhotoOptions = false
    @State private var pickerSource: UIImagePickerController.SourceType?
    @State private var isUploadingPhoto = false
    @State private var photoError: String?
    @State private var showCameraDenied = false
    
    /// e.g. "Male · Voice 3", or "Not set".
    private var voiceSummary: String {
        guard let id = authManager.currentUser?.effectiveVoiceId else { return "Not set" }
        let parts = id.split(separator: "-")
        guard parts.count == 2 else { return "Not set" }
        return "\(parts[0].capitalized) · Voice \(parts[1])"
    }
    
    var body: some View {
        NavigationView {
            Form {
                Section {
                    photoHeader
                }
                .listRowBackground(Color.clear)
                
                Section {
                    HStack {
                        Image(systemName: "person.fill")
                            .foregroundColor(.blue)
                        TextField("Full Name", text: $name)
                    }
                    
                    // Your Let Talk number is changed in Settings › My Let Talk Number (once a year),
                    // not typed here.
                    NavigationLink {
                        MyNumberView().environmentObject(authManager)
                    } label: {
                        HStack {
                            Image(systemName: "phone.fill")
                                .foregroundColor(.green)
                            Text(phone.isEmpty ? "Let Talk Number" : phone)
                                .foregroundColor(.secondary)
                        }
                    }
                    
                    HStack {
                        Image(systemName: "envelope.fill")
                            .foregroundColor(.orange)
                        TextField("Email", text: $email)
                            .keyboardType(.emailAddress)
                            .disabled(true)
                            .foregroundColor(.gray)
                    }
                } header: {
                    Text("Personal Information")
                } footer: {
                    Text("Your email is your sign-in and can't be changed here.")
                }
                
                Section("Voice") {
                    Button {
                        showVoiceSettings = true
                    } label: {
                        HStack {
                            Image(systemName: "waveform")
                                .foregroundColor(.purple)
                            Text("Voice & Gender")
                                .foregroundColor(.primary)
                            Spacer()
                            Text(voiceSummary)
                                .foregroundColor(.secondary)
                            Image(systemName: "chevron.right")
                                .font(.caption)
                                .foregroundColor(.secondary)
                        }
                    }
                }
            }
            .sheet(isPresented: $showVoiceSettings) {
                VoiceSettingsView()
            }
            .confirmationDialog("Profile Photo", isPresented: $showPhotoOptions, titleVisibility: .visible) {
                if UIImagePickerController.isSourceTypeAvailable(.camera) {
                    Button("Take Photo") { openCamera() }
                }
                Button("Choose from Library") { pickerSource = .photoLibrary }
                if authManager.currentUser?.photoURL?.isEmpty == false {
                    Button("Remove Photo", role: .destructive) { removePhoto() }
                }
                Button("Cancel", role: .cancel) { }
            }
            .fullScreenCover(item: $pickerSource) { source in
                SystemImagePicker(source: source) { image in uploadPhoto(image) }
                    .ignoresSafeArea()
            }
            .alert("Photo Not Saved", isPresented: Binding(
                get: { photoError != nil },
                set: { if !$0 { photoError = nil } }
            )) {
                Button("OK", role: .cancel) { }
            } message: {
                Text(photoError ?? "")
            }
            .alert("Camera Access Needed", isPresented: $showCameraDenied) {
                Button("Open Settings") {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                }
                Button("Cancel", role: .cancel) { }
            } message: {
                Text("Turn on Camera for Let Talk in Settings to take a profile photo.")
            }
            .navigationTitle("Edit Profile")
            .navigationBarTitleDisplayMode(.inline)
            .navigationBarItems(
                leading: Button("Cancel") { dismiss() },
                trailing: Button("Save") {
                    saveProfile()
                }
                .disabled(isLoading)
            )
        }
        .onAppear {
            loadProfile()
        }
        .alert("Profile", isPresented: $showAlert) {
            Button("OK") { }
        } message: {
            Text(alertMessage)
        }
    }
    
    /// Tappable 100-pt avatar at the top of Edit Profile.
    private var photoHeader: some View {
        VStack(spacing: DS.spacingS) {
            Button {
                KeyboardDismisser.dismiss()
                showPhotoOptions = true
            } label: {
                ZStack(alignment: .bottomTrailing) {
                    ProfileImageView(imageURL: authManager.currentUser?.photoURL,
                                     placeholderText: Initials.from(name.isEmpty ? (authManager.currentUser?.name ?? "") : name),
                                     size: 100)
                        .overlay {
                            if isUploadingPhoto {
                                Circle().fill(Color.black.opacity(0.45))
                                ProgressView().tint(.white).controlSize(.large)
                            }
                        }
                        .shadow(color: .black.opacity(0.15), radius: 10, y: 4)
                    Image(systemName: "camera.fill")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundColor(.white)
                        .frame(width: 32, height: 32)
                        .background(Circle().fill(Color.blue))
                        .overlay(Circle().stroke(Color(.systemBackground), lineWidth: 3))
                        .offset(x: 2, y: 2)
                }
            }
            .buttonStyle(PressableStyle())
            .disabled(isUploadingPhoto)
            .accessibilityLabel("Profile photo")
            .accessibilityHint("Change or remove your photo")
            
            Text(isUploadingPhoto ? "Uploading…" : (authManager.currentUser?.photoURL?.isEmpty == false ? "Change Photo" : "Add Photo"))
                .font(.subheadline.weight(.semibold))
                .foregroundColor(.blue)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, DS.spacingS)
    }
    
    private func openCamera() {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            pickerSource = .camera
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { granted in
                DispatchQueue.main.async {
                    if granted { pickerSource = .camera } else { showCameraDenied = true }
                }
            }
        default:
            showCameraDenied = true
        }
    }
    
    private func uploadPhoto(_ image: UIImage) {
        isUploadingPhoto = true
        Task {
            do {
                try await authManager.setProfilePhoto(image)
                await MainActor.run {
                    isUploadingPhoto = false
                    Haptics.success()
                }
            } catch {
                await MainActor.run {
                    isUploadingPhoto = false
                    photoError = "Your photo couldn't be uploaded. Check your connection and try again."
                    Haptics.failure()
                }
            }
        }
    }
    
    private func removePhoto() {
        isUploadingPhoto = true
        Task {
            do {
                try await authManager.removeProfilePhoto()
                await MainActor.run { isUploadingPhoto = false }
            } catch {
                await MainActor.run {
                    isUploadingPhoto = false
                    photoError = "Your photo couldn't be removed. Check your connection and try again."
                }
            }
        }
    }
    
    private func loadProfile() {
        guard let user = authManager.currentUser else { return }
        name = user.name
        phone = user.phone
        email = user.email
    }
    
    private func saveProfile() {
        isLoading = true
        
        Task {
            do {
                try await authManager.updateUserProfile(
                    name: name,
                    profileImage: nil
                )
                
                await MainActor.run {
                    isLoading = false
                    alertMessage = "Profile updated successfully!"
                    showAlert = true
                    dismiss()
                }
            } catch {
                await MainActor.run {
                    isLoading = false
                    alertMessage = "Failed to update profile: \(error.localizedDescription)"
                    showAlert = true
                }
            }
        }
    }
}

struct PhoneGeneratorView: View {
    @Environment(\.dismiss) var dismiss
    @EnvironmentObject var authManager: AuthManager
    @State private var generatedNumbers: [String] = []
    @State private var isGenerating = false
    
    var body: some View {
        NavigationView {
            VStack(spacing: 20) {
                Text("Phone Number Generator")
                    .font(.title2)
                    .fontWeight(.bold)
                    .padding(.top)
                
                Button(action: generateNumbers) {
                    HStack {
                        if isGenerating {
                            ProgressView()
                                .progressViewStyle(CircularProgressViewStyle(tint: .white))
                                .scaleEffect(0.8)
                        } else {
                            Image(systemName: "plus.circle.fill")
                        }
                        Text(isGenerating ? "Generating..." : "Generate Numbers")
                    }
                    .font(.headline)
                    .foregroundColor(.white)
                    .frame(maxWidth: .infinity)
                    .padding()
                    .background(Color.green)
                    .cornerRadius(12)
                }
                .disabled(isGenerating)
                
                if !generatedNumbers.isEmpty {
                    List(generatedNumbers, id: \.self) { number in
                        HStack {
                            Text(number)
                                .font(.system(.body, design: .monospaced))
                            Spacer()
                            Button("Copy") {
                                UIPasteboard.general.string = number
                            }
                            .foregroundColor(.blue)
                        }
                    }
                }
                
                Spacer()
            }
            .padding()
            .navigationTitle("Phone Generator")
            .navigationBarTitleDisplayMode(.inline)
            .navigationBarItems(trailing: Button("Done") { dismiss() })
        }
    }
    
    private func generateNumbers() {
        isGenerating = true
        generatedNumbers.removeAll()
        
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.0) {
            // Generate 5 random phone numbers
            for _ in 0..<5 {
                let areaCode = String(format: "%03d", Int.random(in: 200...999))
                let exchange = String(format: "%03d", Int.random(in: 200...999))
                let number = String(format: "%04d", Int.random(in: 0...9999))
                generatedNumbers.append("+1 (\(areaCode)) \(exchange)-\(number)")
            }
            isGenerating = false
        }
    }
}

struct ThemeSettingsView: View {
    @Environment(\.dismiss) var dismiss
    @StateObject private var settingsManager = SettingsManager.shared
    
    var body: some View {
        NavigationView {
            List {
                Section("App Theme") {
                    Text("Choose your preferred theme")
                        .font(.headline)
                    
                    VStack(spacing: 8) {
                        ForEach(AppTheme.allCases, id: \.self) { theme in
                            Button(action: {
                                settingsManager.setTheme(theme)
                            }) {
                                HStack {
                                    Image(systemName: theme.icon)
                                        .foregroundColor(.blue)
                                        .frame(width: 24)
                                    
                                    Text(LocalizedStringKey(theme.displayName))
                                        .foregroundColor(.primary)
                                    
                                    Spacer()
                                    
                                    if settingsManager.settings.theme == theme {
                                        Image(systemName: "checkmark")
                                            .foregroundColor(.blue)
                                            .fontWeight(.bold)
                                    }
                                }
                                .padding(.vertical, 8)
                            }
                            .buttonStyle(PlainButtonStyle())
                        }
                    }
                }
            }
            .navigationTitle("Theme Settings")
            .navigationBarTitleDisplayMode(.inline)
            .navigationBarItems(trailing: Button("Done") { dismiss() })
        }
    }
}


/// Lets the photo picker be shown with `.fullScreenCover(item:)`.
extension UIImagePickerController.SourceType: @retroactive Identifiable {
    public var id: Int { rawValue }
}
