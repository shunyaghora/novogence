import Foundation

public enum SourceType: String, Codable, CaseIterable, Sendable, Identifiable {
    case local
    case smb
    case sftp
    case webdav

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .local: return "Local Folder"
        case .smb: return "Network Share (SMB / NFS / AFP)"
        case .sftp: return "Remote SSH / SFTP"
        case .webdav: return "Remote WebDAV (HTTP / HTTPS)"
        }
    }

    public var shortLabel: String {
        switch self {
        case .local: return "Local"
        case .smb: return "SMB"
        case .sftp: return "SFTP"
        case .webdav: return "WebDAV"
        }
    }

    public var systemImage: String {
        switch self {
        case .local: return "folder.fill"
        case .smb: return "externaldrive.connected.to.line.below.fill"
        case .sftp: return "terminal.fill"
        case .webdav: return "globe"
        }
    }

    public var placeholderLocation: String {
        switch self {
        case .local: return "/Users/you/Music"
        case .smb: return "smb://nas.local/Music"
        case .sftp: return "sftp://user@music-server.local/mnt/music"
        case .webdav: return "https://cloud.example.com/remote.php/dav/files/user/Music"
        }
    }
}

public struct MusicSource: Codable, Identifiable, Hashable, Sendable {
    public var id: UUID
    public var name: String
    public var type: SourceType
    public var location: String
    public var recursive: Bool
    public var isEnabled: Bool
    public var username: String?
    public var sshPort: Int?
    public var sshIdentityFile: String?

    public init(
        id: UUID = UUID(),
        name: String,
        type: SourceType,
        location: String,
        recursive: Bool = true,
        isEnabled: Bool = true,
        username: String? = nil,
        sshPort: Int? = nil,
        sshIdentityFile: String? = nil
    ) {
        self.id = id
        self.name = name
        self.type = type
        self.location = location
        self.recursive = recursive
        self.isEnabled = isEnabled
        self.username = username
        self.sshPort = sshPort
        self.sshIdentityFile = sshIdentityFile
    }
}
