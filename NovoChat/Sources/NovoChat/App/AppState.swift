import AppKit
import Foundation
import NovoChatCore
import Observation
import UniformTypeIdentifiers

struct PendingApprovalPrompt: Identifiable {
    let id = UUID()
    let request: ToolApprovalRequest
    let continuation: CheckedContinuation<Bool, Never>
}

@MainActor
@Observable
final class AppState {
    // Persistent services
    private let configStore = ConfigStore()
    private let secretStore = SecretStore()
    private let openAIClient = OpenAIClient()
    private let searchService = DuckDuckGoSearchService()
    let mcpManager = MCPManager()
    private var database: DatabaseManager?
    private let orchestrator: ChatOrchestrator

    // Configuration
    var config: AppConfig = AppConfig()
    var apiKeys: [UUID: String] = [:]

    // Active Provider & Models
    var selectedProviderID: UUID?
    var selectedModelID: String = ""
    var modelsByProvider: [UUID: [ModelInfo]] = [:]
    var isFetchingModels = false
    var lastModelFetchError: String?

    // Conversations (Temporary by default!)
    var currentConversation: Conversation = Conversation(title: "Temporary Chat", isTemporary: true)
    var savedConversations: [ConversationSummary] = []
    var sidebarSearchQuery: String = ""

    // Composer & Attachments
    var composerText: String = ""
    var pendingAttachments: [ChatAttachment] = []
    var isProcessingAttachment = false

    // Tools, Skills & MCP
    var webSearchEnabled: Bool = false
    var activeMCPServerIDs: Set<UUID> = []
    var mcpSnapshots: [UUID: MCPServerSnapshot] = [:]
    var availableSkills: [SkillDefinition] = []
    var activeSkillIDs: Set<String> = []

    // Generation state
    var isGenerating = false
    private var generationTask: Task<Void, Never>?
    var pendingApproval: PendingApprovalPrompt?

    // Modals & Alerts
    var showingSaveChatSheet = false
    var showingSettingsSheet = false
    var settingsSelectedTab: SettingsTab = .connections
    var errorBanner: String?
    var statusToast: String?

    init() {
        self.orchestrator = ChatOrchestrator(
            openAIClient: openAIClient,
            searchService: searchService,
            mcpManager: mcpManager
        )
        do {
            self.database = try DatabaseManager()
        } catch {
            self.errorBanner = "Database initialization error: \(error.localizedDescription)"
        }
        Task {
            await bootstrap()
        }
    }

    var activeProvider: APIProviderConfig? {
        if let id = selectedProviderID, let match = config.providers.first(where: { $0.id == id }) {
            return match
        }
        return config.providers.first
    }

    var availableModelsForActiveProvider: [ModelInfo] {
        guard let provider = activeProvider else { return [] }
        let fetched = modelsByProvider[provider.id] ?? []
        var combined = fetched
        for manual in provider.manualModelIDs where !manual.isEmpty && !combined.contains(where: { $0.id == manual }) {
            combined.append(ModelInfo(id: manual, ownedBy: "manual"))
        }
        return combined
    }

    var activeMCPToolCount: Int {
        var count = 0
        for server in config.mcpServers where server.enabled && activeMCPServerIDs.contains(server.id) {
            if let snap = mcpSnapshots[server.id] {
                count += snap.tools.filter { !server.disabledTools.contains($0.name) }.count
            }
        }
        return count
    }

    var activeSkills: [SkillDefinition] {
        availableSkills.filter { activeSkillIDs.contains($0.id) }
    }

    // MARK: - Bootstrap

    func bootstrap() async {
        let loaded = await configStore.load()
        self.config = loaded
        await secretStore.setUseKeychain(loaded.useKeychainForSecrets)

        // Load API keys
        var keys: [UUID: String] = [:]
        for provider in loaded.providers {
            if let key = await secretStore.loadAPIKey(for: provider.id) {
                keys[provider.id] = key
            }
        }
        self.apiKeys = keys

        // Apply defaults
        self.selectedProviderID = loaded.defaultProviderID ?? loaded.providers.first?.id
        self.selectedModelID = loaded.defaultModelID ?? ""
        self.webSearchEnabled = loaded.webSearchEnabledByDefault
        self.activeMCPServerIDs = Set(loaded.mcpServers.filter(\.enabled).map(\.id))

        // Load local .md skills
        reloadSkills()

        // Always start in Temporary Mode by default
        startNewTemporaryChat()

        // Load saved conversation summaries for sidebar
        await reloadSidebar()

        // Fetch models from default provider in background
        if let provider = activeProvider {
            await refreshModels(for: provider, silent: true)
        }

        // Sync enabled MCP servers in background
        if !loaded.mcpServers.isEmpty {
            await syncMCPServers()
        }
    }

    func shutdown() async {
        generationTask?.cancel()
        await mcpManager.disconnectAll()
    }

    // MARK: - Persistence & Config

    func saveConfig() {
        let snapshot = config
        Task {
            await secretStore.setUseKeychain(snapshot.useKeychainForSecrets)
            do {
                try await configStore.save(snapshot)
            } catch {
                self.errorBanner = "Failed to save settings: \(error.localizedDescription)"
            }
        }
    }

    func updateAPIKey(_ key: String, for providerID: UUID) {
        apiKeys[providerID] = key
        Task {
            do {
                try await secretStore.saveAPIKey(key, for: providerID)
            } catch {
                self.errorBanner = "Failed to save API key: \(error.localizedDescription)"
            }
        }
    }

    func setDefaultModel(providerID: UUID, modelID: String) {
        config.defaultProviderID = providerID
        config.defaultModelID = modelID
        selectedProviderID = providerID
        selectedModelID = modelID
        currentConversation.providerID = providerID
        currentConversation.modelID = modelID
        saveConfig()
        showToast("Default model set to \(modelID)")
    }

    func selectModel(providerID: UUID, modelID: String) {
        selectedProviderID = providerID
        selectedModelID = modelID
        currentConversation.providerID = providerID
        currentConversation.modelID = modelID
    }

    func refreshModels(for provider: APIProviderConfig, silent: Bool = false) async {
        isFetchingModels = true
        lastModelFetchError = nil
        defer { isFetchingModels = false }

        let key = apiKeys[provider.id]
        do {
            let result = try await openAIClient.fetchModels(provider: provider, apiKey: key)
            modelsByProvider[provider.id] = result.models
            if selectedProviderID == provider.id {
                if selectedModelID.isEmpty, let first = result.models.first {
                    selectedModelID = first.id
                    currentConversation.modelID = first.id
                }
            }
            if !silent {
                showToast("Loaded \(result.models.count) model\(result.models.count == 1 ? "" : "s") (\(result.latencyMs) ms)")
            }
        } catch {
            lastModelFetchError = error.localizedDescription
            if !silent {
                errorBanner = "Could not load models from \(provider.name): \(error.localizedDescription)"
            }
        }
    }

    func testConnection(provider: APIProviderConfig) async -> Result<ModelFetchResult, Error> {
        let key = apiKeys[provider.id]
        do {
            let res = try await openAIClient.fetchModels(provider: provider, apiKey: key)
            modelsByProvider[provider.id] = res.models
            return .success(res)
        } catch {
            return .failure(error)
        }
    }

    // MARK: - Conversations (Temporary by default, Explicit Save)

    func startNewTemporaryChat() {
        stopGeneration()
        let defaultProvider = config.defaultProviderID ?? config.providers.first?.id
        selectedProviderID = defaultProvider
        let defaultModel = config.defaultModelID ?? availableModelsForActiveProvider.first?.id ?? ""
        selectedModelID = defaultModel

        currentConversation = Conversation(
            title: "Temporary Chat",
            isTemporary: true,
            isPinned: false,
            providerID: defaultProvider,
            modelID: defaultModel.isEmpty ? nil : defaultModel,
            messages: []
        )
        pendingAttachments = []
        composerText = ""
        errorBanner = nil
        let validIDs = Set(availableSkills.map(\.id))
        activeSkillIDs = config.defaultEnabledSkillIDs.intersection(validIDs)
    }

    func reloadSidebar() async {
        guard let database else { return }
        do {
            savedConversations = try await database.listConversationSummaries(searchQuery: sidebarSearchQuery)
        } catch {
            errorBanner = "Failed to load saved chats: \(error.localizedDescription)"
        }
    }

    func selectSavedConversation(id: UUID) async {
        stopGeneration()
        guard let database else { return }
        do {
            if let loaded = try await database.loadConversation(id: id) {
                currentConversation = loaded
                if let pid = loaded.providerID, config.providers.contains(where: { $0.id == pid }) {
                    selectedProviderID = pid
                }
                if let mid = loaded.modelID, !mid.isEmpty {
                    selectedModelID = mid
                }
                pendingAttachments = []
                errorBanner = nil
            }
        } catch {
            errorBanner = "Failed to open chat: \(error.localizedDescription)"
        }
    }

    func saveCurrentConversation(title: String) async {
        let cleanedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanedTitle.isEmpty else { return }

        currentConversation.title = cleanedTitle
        currentConversation.isTemporary = false
        currentConversation.providerID = selectedProviderID
        currentConversation.modelID = selectedModelID.isEmpty ? currentConversation.modelID : selectedModelID
        currentConversation.updatedAt = Date()

        await persistCurrentIfSaved()
        await reloadSidebar()
        showToast("Saved chat \"\(cleanedTitle)\"")
    }

    func generateAITitleForCurrentChat() async throws -> String {
        guard let provider = activeProvider,
              !selectedModelID.isEmpty,
              let firstUser = currentConversation.messages.first(where: { $0.role == .user }) else {
            return currentConversation.suggestedTitle
        }
        var userSummary = firstUser.content.trimmingCharacters(in: .whitespacesAndNewlines)
        if !firstUser.attachments.isEmpty {
            let fileNames = firstUser.attachments.map(\.filename).joined(separator: ", ")
            userSummary = userSummary.isEmpty
                ? "Attached files: \(fileNames)"
                : "\(userSummary) [Attachments: \(fileNames)]"
        }
        let firstAssistant = currentConversation.messages.first(where: { $0.role == .assistant })?.content ?? ""
        return try await openAIClient.generateTitle(
            provider: provider,
            apiKey: apiKeys[provider.id],
            modelID: selectedModelID,
            userPrompt: userSummary,
            assistantReply: firstAssistant
        )
    }

    func renameConversation(id: UUID, newTitle: String) async {
        let trimmed = newTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let database else { return }
        do {
            try await database.renameConversation(id: id, newTitle: trimmed)
            if currentConversation.id == id {
                currentConversation.title = trimmed
            }
            await reloadSidebar()
        } catch {
            errorBanner = "Rename failed: \(error.localizedDescription)"
        }
    }

    func togglePinConversation(id: UUID, currentPinned: Bool) async {
        guard let database else { return }
        do {
            try await database.setPinned(id: id, pinned: !currentPinned)
            if currentConversation.id == id {
                currentConversation.isPinned = !currentPinned
            }
            await reloadSidebar()
        } catch {
            errorBanner = "Pin toggle failed: \(error.localizedDescription)"
        }
    }

    func deleteConversation(id: UUID) async {
        guard let database else { return }
        do {
            try await database.deleteConversation(id: id)
            if currentConversation.id == id {
                startNewTemporaryChat()
            }
            await reloadSidebar()
        } catch {
            errorBanner = "Delete failed: \(error.localizedDescription)"
        }
    }

    func exportCurrentConversation(asJSON: Bool = false) {
        let panel = NSSavePanel()
        let safeName = currentConversation.title
            .replacingOccurrences(of: "/", with: "-")
            .replacingOccurrences(of: ":", with: "-")
        panel.nameFieldStringValue = "\(safeName).\(asJSON ? "json" : "md")"
        panel.allowedContentTypes = [asJSON ? .json : .plainText]

        guard panel.runModal() == .OK, let url = panel.url else { return }
        do {
            if asJSON {
                let encoder = JSONEncoder()
                encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
                encoder.dateEncodingStrategy = .iso8601
                let data = try encoder.encode(currentConversation)
                try data.write(to: url)
            } else {
                let md = DatabaseManager.exportMarkdown(currentConversation)
                try md.write(to: url, atomically: true, encoding: .utf8)
            }
            showToast("Exported \(url.lastPathComponent)")
        } catch {
            errorBanner = "Export failed: \(error.localizedDescription)"
        }
    }

    private func persistCurrentIfSaved() async {
        guard !currentConversation.isTemporary, let database else { return }
        do {
            try await database.saveConversation(currentConversation)
        } catch {
            errorBanner = "Failed to auto-save chat: \(error.localizedDescription)"
        }
    }

    // MARK: - Attachments (100% Local Parsing)

    func attachFiles(urls: [URL]) {
        guard !urls.isEmpty else { return }
        let options = AttachmentProcessingOptions(
            maxDocumentCharacters: config.generation.maxDocumentCharacters,
            enableImageOCR: config.generation.enableImageOCR,
            enableScannedPDFOCR: config.generation.enableScannedPDFOCR
        )
        isProcessingAttachment = true
        Task.detached { [weak self] in
            var added: [ChatAttachment] = []
            var errors: [String] = []
            for url in urls {
                do {
                    let attachment = try AttachmentProcessor.processFile(at: url, options: options)
                    added.append(attachment)
                } catch {
                    errors.append("\(url.lastPathComponent): \(error.localizedDescription)")
                }
            }
            await MainActor.run {
                guard let self else { return }
                self.pendingAttachments.append(contentsOf: added)
                self.isProcessingAttachment = false
                if !errors.isEmpty {
                    self.errorBanner = errors.joined(separator: "\n")
                }
            }
        }
    }

    func attachImageFromPasteboard() -> Bool {
        let pb = NSPasteboard.general
        if let fileURLs = pb.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL],
           !fileURLs.isEmpty {
            attachFiles(urls: fileURLs)
            return true
        }
        let imageTypes: [NSPasteboard.PasteboardType] = [.png, .tiff]
        for type in imageTypes {
            if let data = pb.data(forType: type) {
                let enableOCR = config.generation.enableImageOCR
                isProcessingAttachment = true
                Task.detached { [weak self] in
                    do {
                        let name = "Pasted-Image-\(Int(Date().timeIntervalSince1970)).png"
                        let attachment = try ImageProcessor.processImageData(
                            data,
                            filename: name,
                            enableOCR: enableOCR
                        )
                        await MainActor.run {
                            self?.pendingAttachments.append(attachment)
                            self?.isProcessingAttachment = false
                        }
                    } catch {
                        await MainActor.run {
                            self?.errorBanner = error.localizedDescription
                            self?.isProcessingAttachment = false
                        }
                    }
                }
                return true
            }
        }
        return false
    }

    func removePendingAttachment(id: UUID) {
        pendingAttachments.removeAll { $0.id == id }
    }

    // MARK: - Chat Sending & Tool Orchestration

    func sendMessage() {
        let text = composerText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty || !pendingAttachments.isEmpty else { return }
        guard !isGenerating else { return }
        guard let provider = activeProvider else {
            errorBanner = "Please add an API provider in Settings."
            showingSettingsSheet = true
            return
        }
        let model = selectedModelID.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !model.isEmpty else {
            errorBanner = "Please select a model (or configure your LM Studio server in Settings)."
            return
        }

        // Detect optional `/skill-slug` prefix invocation
        var finalText = text
        var turnExtraSkill: SkillDefinition?
        if let slashMatch = SkillManager.extractSlashInvokedSkill(from: text, availableSkills: availableSkills) {
            turnExtraSkill = slashMatch.skill
            activeSkillIDs.insert(slashMatch.skill.id)
            if !slashMatch.remainder.isEmpty {
                finalText = slashMatch.remainder
            }
        }

        let userMessage = ChatMessage(
            role: .user,
            content: finalText,
            attachments: pendingAttachments
        )
        composerText = ""
        pendingAttachments = []
        errorBanner = nil

        currentConversation.messages.append(userMessage)
        currentConversation.providerID = provider.id
        currentConversation.modelID = model
        currentConversation.updatedAt = Date()

        startAssistantGeneration(provider: provider, modelID: model, extraSkill: turnExtraSkill)
    }

    func regenerateLastResponse() {
        guard !isGenerating else { return }
        guard let provider = activeProvider, !selectedModelID.isEmpty else { return }
        if currentConversation.messages.last?.role == .assistant {
            currentConversation.messages.removeLast()
        }
        guard currentConversation.messages.contains(where: { $0.role == .user }) else { return }
        startAssistantGeneration(provider: provider, modelID: selectedModelID)
    }

    func stopGeneration() {
        if let approval = pendingApproval {
            approval.continuation.resume(returning: false)
            pendingApproval = nil
        }
        generationTask?.cancel()
        generationTask = nil
        isGenerating = false
        if let lastIdx = currentConversation.messages.indices.last,
           currentConversation.messages[lastIdx].isStreaming {
            currentConversation.messages[lastIdx].isStreaming = false
        }
    }

    func resolveToolApproval(approved: Bool) {
        if let approval = pendingApproval {
            pendingApproval = nil
            approval.continuation.resume(returning: approved)
        }
    }

    private func startAssistantGeneration(
        provider: APIProviderConfig,
        modelID: String,
        extraSkill: SkillDefinition? = nil
    ) {
        isGenerating = true
        let history = currentConversation.messages
        var skillsForTurn = activeSkills
        if let extraSkill, !skillsForTurn.contains(where: { $0.id == extraSkill.id }) {
            skillsForTurn.append(extraSkill)
        }
        let runConfig = ChatRunConfiguration(
            provider: provider,
            apiKey: apiKeys[provider.id],
            modelID: modelID,
            generation: config.generation,
            webSearchEnabled: webSearchEnabled,
            mcpServerConfigs: config.mcpServers,
            activeMCPServerIDs: activeMCPServerIDs,
            activeSkills: skillsForTurn
        )

        generationTask = Task {
            await persistCurrentIfSaved()
            var assistantMessageID: UUID?

            do {
                _ = try await orchestrator.runAssistantTurn(
                    history: history,
                    config: runConfig,
                    onEvent: { [weak self] event in
                        await MainActor.run {
                            guard let self else { return }
                            switch event {
                            case .updateAssistantMessage(let updated), .finishedAssistantMessage(let updated):
                                if let existingID = assistantMessageID,
                                   let idx = self.currentConversation.messages.firstIndex(where: { $0.id == existingID }) {
                                    self.currentConversation.messages[idx] = updated
                                } else {
                                    assistantMessageID = updated.id
                                    self.currentConversation.messages.append(updated)
                                }
                                self.currentConversation.updatedAt = Date()
                            }
                        }
                    },
                    onRequestApproval: { [weak self] request in
                        guard let self else { return false }
                        return await withCheckedContinuation { continuation in
                            Task { @MainActor in
                                self.pendingApproval = PendingApprovalPrompt(
                                    request: request,
                                    continuation: continuation
                                )
                            }
                        }
                    }
                )
            } catch {
                if !Task.isCancelled {
                    self.errorBanner = error.localizedDescription
                    if let id = assistantMessageID,
                       let idx = self.currentConversation.messages.firstIndex(where: { $0.id == id }) {
                        self.currentConversation.messages[idx].isStreaming = false
                        if self.currentConversation.messages[idx].content.isEmpty {
                            self.currentConversation.messages[idx].content = "_Error: \(error.localizedDescription)_"
                        }
                    }
                }
            }

            self.isGenerating = false
            self.generationTask = nil
            await self.persistCurrentIfSaved()
            if !self.currentConversation.isTemporary {
                await self.reloadSidebar()
            }
        }
    }

    // MARK: - MCP Management

    func syncMCPServers() async {
        let snapshots = await mcpManager.syncServers(config.mcpServers)
        self.mcpSnapshots = snapshots
        let enabledIDs = Set(config.mcpServers.filter(\.enabled).map(\.id))
        // Keep active set aligned with enabled servers
        activeMCPServerIDs = activeMCPServerIDs.intersection(enabledIDs)
        for id in enabledIDs where !activeMCPServerIDs.contains(id) {
            activeMCPServerIDs.insert(id)
        }
    }

    func reconnectMCPServer(_ server: MCPServerConfig) async {
        let snapshot = await mcpManager.connectServer(server)
        mcpSnapshots[server.id] = snapshot
        if server.enabled {
            activeMCPServerIDs.insert(server.id)
        }
    }

    func removeMCPServer(id: UUID) async {
        config.mcpServers.removeAll { $0.id == id }
        activeMCPServerIDs.remove(id)
        mcpSnapshots.removeValue(forKey: id)
        await mcpManager.disconnectServer(id: id)
        saveConfig()
    }

    // MARK: - Skills (.md) Management

    func reloadSkills() {
        let loaded = SkillManager.loadSkills(
            additionalDirectories: config.additionalSkillDirectories
        )
        availableSkills = loaded
        let validIDs = Set(loaded.map(\.id))
        activeSkillIDs = activeSkillIDs.intersection(validIDs)
        for defID in config.defaultEnabledSkillIDs where validIDs.contains(defID) {
            if currentConversation.messages.isEmpty {
                activeSkillIDs.insert(defID)
            }
        }
    }

    func toggleSkillForCurrentChat(id: String) {
        if activeSkillIDs.contains(id) {
            activeSkillIDs.remove(id)
        } else {
            activeSkillIDs.insert(id)
        }
    }

    func toggleDefaultSkill(id: String) {
        if config.defaultEnabledSkillIDs.contains(id) {
            config.defaultEnabledSkillIDs.remove(id)
        } else {
            config.defaultEnabledSkillIDs.insert(id)
            activeSkillIDs.insert(id)
        }
        saveConfig()
    }

    func importSkillFiles(urls: [URL]) {
        do {
            let imported = try SkillManager.importSkillFiles(urls: urls)
            reloadSkills()
            if !imported.isEmpty {
                showToast("Imported \(imported.count) skill\(imported.count == 1 ? "" : "s")")
            }
        } catch {
            errorBanner = "Skill import failed: \(error.localizedDescription)"
        }
    }

    @discardableResult
    func saveManagedSkill(
        existingFilePath: String? = nil,
        name: String,
        description: String,
        instructions: String
    ) -> SkillDefinition? {
        do {
            let saved = try SkillManager.saveManagedSkill(
                existingFilePath: existingFilePath,
                name: name,
                description: description,
                instructions: instructions
            )
            reloadSkills()
            showToast("Saved skill \"\(saved.name)\"")
            return saved
        } catch {
            errorBanner = "Failed to save skill: \(error.localizedDescription)"
            return nil
        }
    }

    func deleteSkill(_ skill: SkillDefinition) {
        do {
            try SkillManager.deleteManagedSkill(skill)
            activeSkillIDs.remove(skill.id)
            config.defaultEnabledSkillIDs.remove(skill.id)
            saveConfig()
            reloadSkills()
            showToast("Deleted skill \"\(skill.name)\"")
        } catch {
            errorBanner = error.localizedDescription
        }
    }

    func addSkillDirectory(path: String) {
        let trimmed = path.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !config.additionalSkillDirectories.contains(trimmed) else { return }
        config.additionalSkillDirectories.append(trimmed)
        saveConfig()
        reloadSkills()
    }

    func removeSkillDirectory(path: String) {
        config.additionalSkillDirectories.removeAll { $0 == path }
        saveConfig()
        reloadSkills()
    }

    func showToast(_ message: String) {
        statusToast = message
        Task {
            try? await Task.sleep(nanoseconds: 2_500_000_000)
            if self.statusToast == message {
                self.statusToast = nil
            }
        }
    }
}

enum SettingsTab: String, Hashable {
    case connections
    case skills
    case mcp
    case tools
}
