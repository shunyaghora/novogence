import AppKit
import NovoTunesCore
import SwiftUI

struct SettingsView: View {
    @Bindable var library: LibraryViewModel
    @State private var editingSource: MusicSource?
    @State private var showingNewSourceSheet = false

    var body: some View {
        TabView {
            sourcesTab
                .tabItem {
                    Label("Music Folders", systemImage: "folder.badge.gearshape")
                }

            playbackAndCacheTab
                .tabItem {
                    Label("Playback & Cache", systemImage: "slider.horizontal.3")
                }
        }
        .padding()
        .frame(minWidth: 620, minHeight: 420)
        .sheet(isPresented: $showingNewSourceSheet) {
            SourceEditorSheet(existingSource: nil, initialType: .local) { newSource, password in
                library.addSource(newSource, password: password)
            }
        }
        .sheet(item: $editingSource) { source in
            SourceEditorSheet(existingSource: source, initialType: source.type) { updated, password in
                library.updateSource(updated, newPassword: password)
            }
        }
    }

    private var sourcesTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Configured Music Sources")
                        .font(.headline)
                    Text("Add local folders, SMB/NFS/AFP network shares, SSH/SFTP hosts, or WebDAV servers.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Button {
                    library.quickAddLocalFolder()
                } label: {
                    Label("Add Local…", systemImage: "folder.badge.plus")
                }
                Button {
                    showingNewSourceSheet = true
                } label: {
                    Label("Add Source…", systemImage: "plus")
                }
                .buttonStyle(.borderedProminent)
            }

            List {
                if library.config.sources.isEmpty {
                    Text("No music sources configured yet.")
                        .foregroundStyle(.secondary)
                        .padding(.vertical, 20)
                } else {
                    ForEach(library.config.sources) { source in
                        sourceRow(source)
                    }
                }
            }
            .listStyle(.bordered)

            HStack {
                Text("Config file: \(library.configStore.configURL.path)")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)
                Spacer()
                Button("Reveal in Finder") {
                    library.revealConfigFileInFinder()
                }
                .controlSize(.small)
            }
        }
    }

    private func sourceRow(_ source: MusicSource) -> some View {
        HStack(spacing: 10) {
            Toggle("", isOn: Binding(
                get: { source.isEnabled },
                set: { enabled in
                    var updated = source
                    updated.isEnabled = enabled
                    library.updateSource(updated, newPassword: nil)
                }
            ))
            .labelsHidden()

            Image(systemName: source.type.systemImage)
                .foregroundStyle(source.isEnabled ? Color.accentColor : Color.secondary)
                .frame(width: 20)

            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(source.name)
                        .font(.subheadline.weight(.medium))
                    Text(source.type.shortLabel)
                        .font(.caption2.weight(.semibold))
                        .padding(.horizontal, 5)
                        .padding(.vertical, 1)
                        .background(Color.accentColor.opacity(0.14), in: Capsule())
                    if source.recursive {
                        Text("Recursive")
                            .font(.caption2)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 1)
                            .background(Color.secondary.opacity(0.14), in: Capsule())
                    }
                }
                Text(source.location)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)

                if case .error(let msg) = library.syncStates[source.id] {
                    Text(msg)
                        .font(.caption2)
                        .foregroundStyle(.red)
                        .lineLimit(2)
                } else if case .ready(let count) = library.syncStates[source.id] {
                    Text("\(count) audio \(count == 1 ? "file" : "files") indexed")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }
            }

            Spacer()

            Button {
                Task { await library.rescanSource(source) }
            } label: {
                Image(systemName: "arrow.clockwise")
            }
            .buttonStyle(.borderless)
            .help("Rescan this source")

            Button("Edit") {
                editingSource = source
            }
            .controlSize(.small)

            Button(role: .destructive) {
                library.removeSource(source)
            } label: {
                Image(systemName: "trash")
            }
            .buttonStyle(.borderless)
            .help("Remove source")
        }
        .padding(.vertical, 4)
    }

    private var playbackAndCacheTab: some View {
        Form {
            Section("Browsing Defaults") {
                Toggle("Include subfolders when viewing a folder", isOn: Binding(
                    get: { library.includeSubfolders },
                    set: { val in
                        library.includeSubfolders = val
                        library.saveConfig()
                    }
                ))
            }

            Section("Remote Playback Cache (SFTP / WebDAV)") {
                HStack {
                    Text("Maximum cache size:")
                    Slider(
                        value: Binding(
                            get: { Double(library.config.remoteCacheMaxMB) },
                            set: { library.updateCacheLimit(maxMB: Int($0)) }
                        ),
                        in: 128...4096,
                        step: 128
                    )
                    Text("\(library.config.remoteCacheMaxMB) MB")
                        .monospacedDigit()
                        .frame(width: 68, alignment: .trailing)
                }

                HStack {
                    Text("Current cache usage: \(library.cacheSizeLabel)")
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button("Clear Remote Cache") {
                        library.clearRemoteCache()
                    }
                }
            }
        }
        .formStyle(.grouped)
        .onAppear {
            Task { await library.refreshCacheSizeLabel() }
        }
    }
}

struct SourceEditorSheet: View {
    let existingSource: MusicSource?
    let onSave: (MusicSource, String?) -> Void

    @Environment(\.dismiss) private var dismiss

    @State private var name: String
    @State private var type: SourceType
    @State private var location: String
    @State private var recursive: Bool
    @State private var isEnabled: Bool
    @State private var username: String
    @State private var password: String = ""
    @State private var passwordModified = false
    @State private var sshPortText: String
    @State private var sshIdentityFile: String

    init(existingSource: MusicSource?, initialType: SourceType = .local, onSave: @escaping (MusicSource, String?) -> Void) {
        self.existingSource = existingSource
        self.onSave = onSave
        _name = State(initialValue: existingSource?.name ?? "")
        _type = State(initialValue: existingSource?.type ?? initialType)
        _location = State(initialValue: existingSource?.location ?? "")
        _recursive = State(initialValue: existingSource?.recursive ?? true)
        _isEnabled = State(initialValue: existingSource?.isEnabled ?? true)
        _username = State(initialValue: existingSource?.username ?? "")
        _sshPortText = State(initialValue: existingSource?.sshPort.map(String.init) ?? "22")
        _sshIdentityFile = State(initialValue: existingSource?.sshIdentityFile ?? "")
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text(existingSource == nil ? "Add Music Source" : "Edit Music Source")
                    .font(.headline)
                Spacer()
            }
            .padding()

            Divider()

            Form {
                Picker("Source Type", selection: $type) {
                    ForEach(SourceType.allCases) { sourceType in
                        Text(sourceType.displayName).tag(sourceType)
                    }
                }

                TextField("Display Name", text: $name, prompt: Text("e.g. Home NAS Music"))

                HStack {
                    TextField(
                        locationFieldLabel,
                        text: $location,
                        prompt: Text(type.placeholderLocation)
                    )
                    if type == .local {
                        Button("Browse…") {
                            pickLocalDirectory()
                        }
                    }
                }

                Toggle("Scan subfolders recursively", isOn: $recursive)
                Toggle("Enabled", isOn: $isEnabled)

                if type != .local {
                    Section("Remote Connection & Authentication") {
                        TextField("Username (optional)", text: $username)

                        if type == .smb || type == .webdav {
                            SecureField(
                                existingSource == nil ? "Password (optional, stored in Keychain)" : "Leave blank to keep existing Keychain password",
                                text: $password
                            )
                            .onChange(of: password) { _, _ in
                                passwordModified = true
                            }
                        }

                        if type == .sftp {
                            TextField("SSH Port", text: $sshPortText, prompt: Text("22"))
                            HStack {
                                TextField("SSH Private Key (optional)", text: $sshIdentityFile, prompt: Text("~/.ssh/id_ed25519"))
                                Button("Browse…") {
                                    pickSSHKey()
                                }
                            }
                            Text("SFTP uses macOS ssh/scp with your SSH keys, ~/.ssh/config, or ssh-agent.")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }

                        if type == .webdav {
                            Text("Supports standard WebDAV servers (Nextcloud, OwnCloud, Synology, Apache/Nginx DAV) over HTTP or HTTPS.")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }

                        if type == .smb {
                            Text("Enter smb://host/share[/subpath], nfs://host/export, afp://host/share, or an already-mounted /Volumes/... path.")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
            }
            .formStyle(.grouped)

            Divider()

            HStack {
                Spacer()
                Button("Cancel") {
                    dismiss()
                }
                .keyboardShortcut(.cancelAction)

                Button(existingSource == nil ? "Add Source" : "Save Changes") {
                    save()
                }
                .buttonStyle(.borderedProminent)
                .keyboardShortcut(.defaultAction)
                .disabled(location.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            .padding()
        }
        .frame(width: 540, height: 470)
    }

    private var locationFieldLabel: String {
        switch type {
        case .local: return "Folder Path"
        case .smb: return "Share URL or Path"
        case .sftp: return "SFTP URL"
        case .webdav: return "WebDAV URL"
        }
    }

    private func pickLocalDirectory() {
        let panel = NSOpenPanel()
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.allowsMultipleSelection = false
        if panel.runModal() == .OK, let url = panel.url {
            location = url.path
            if name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                name = url.lastPathComponent
            }
        }
    }

    private func pickSSHKey() {
        let panel = NSOpenPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.showsHiddenFiles = true
        panel.directoryURL = URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent(".ssh")
        if panel.runModal() == .OK, let url = panel.url {
            sshIdentityFile = url.path
        }
    }

    private func save() {
        let trimmedLocation = location.trimmingCharacters(in: .whitespacesAndNewlines)
        let derivedName = name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? URL(string: trimmedLocation)?.lastPathComponent ?? (trimmedLocation as NSString).lastPathComponent
            : name.trimmingCharacters(in: .whitespacesAndNewlines)

        let source = MusicSource(
            id: existingSource?.id ?? UUID(),
            name: derivedName.isEmpty ? type.shortLabel : derivedName,
            type: type,
            location: trimmedLocation,
            recursive: recursive,
            isEnabled: isEnabled,
            username: username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : username.trimmingCharacters(in: .whitespacesAndNewlines),
            sshPort: type == .sftp ? Int(sshPortText.trimmingCharacters(in: .whitespacesAndNewlines)) : nil,
            sshIdentityFile: type == .sftp && !sshIdentityFile.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                ? sshIdentityFile.trimmingCharacters(in: .whitespacesAndNewlines)
                : nil
        )

        let passwordToSave: String?
        if existingSource == nil {
            passwordToSave = password.isEmpty ? nil : password
        } else {
            passwordToSave = passwordModified ? password : nil
        }

        onSave(source, passwordToSave)
        dismiss()
    }
}
