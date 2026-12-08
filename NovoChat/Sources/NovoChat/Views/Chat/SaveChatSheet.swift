import NovoChatCore
import SwiftUI

struct SaveChatSheet: View {
    @Bindable var appState: AppState
    @Environment(\.dismiss) private var dismiss

    @State private var title: String = ""
    @State private var isGeneratingTitle = false
    @State private var titleError: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(spacing: 10) {
                Image(systemName: "bookmark.fill")
                    .font(.title2)
                    .foregroundStyle(Color.accentColor)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Save Conversation")
                        .font(.headline)
                    Text("Save this temporary chat locally to your sidebar.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }

            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text("Conversation Title")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button {
                        isGeneratingTitle = true
                        titleError = nil
                        Task {
                            do {
                                let generated = try await appState.generateAITitleForCurrentChat()
                                title = generated
                            } catch {
                                titleError = error.localizedDescription
                            }
                            isGeneratingTitle = false
                        }
                    } label: {
                        HStack(spacing: 4) {
                            if isGeneratingTitle {
                                ProgressView().controlSize(.mini)
                            } else {
                                Image(systemName: "sparkles")
                            }
                            Text("Generate with AI")
                        }
                        .font(.caption)
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                    .disabled(isGeneratingTitle || appState.selectedModelID.isEmpty)
                }

                TextField("Enter a title for this chat...", text: $title)
                    .textFieldStyle(.roundedBorder)
                    .onSubmit {
                        saveAndClose()
                    }

                if let titleError {
                    Text(titleError)
                        .font(.caption)
                        .foregroundStyle(.red)
                        .lineLimit(2)
                }
            }

            HStack {
                Spacer()
                Button("Cancel") {
                    dismiss()
                }
                .keyboardShortcut(.cancelAction)

                Button("Save Chat") {
                    saveAndClose()
                }
                .buttonStyle(.borderedProminent)
                .keyboardShortcut(.defaultAction)
                .disabled(title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
        .padding(20)
        .frame(width: 420)
        .onAppear {
            title = appState.currentConversation.suggestedTitle
        }
    }

    private func saveAndClose() {
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        Task {
            await appState.saveCurrentConversation(title: trimmed)
            dismiss()
        }
    }
}
