import Foundation
import NetFS

public enum SMBMountError: LocalizedError, Sendable {
    case invalidURL(String)
    case mountFailed(status: Int32, url: String)
    case mountPointUnavailable

    public var errorDescription: String? {
        switch self {
        case .invalidURL(let raw):
            return "Invalid network share URL: \(raw)"
        case .mountFailed(let status, let url):
            return "Failed to mount \(url) (OSStatus \(status)). Verify the host, share name, and credentials."
        case .mountPointUnavailable:
            return "Network share mounted, but macOS did not return a local mount path."
        }
    }
}

public struct SMBMountService: Sendable {
    public init() {}

    /// Resolves a configured SMB/AFP/NFS source to a local filesystem directory URL,
    /// mounting the share via macOS NetFS if needed.
    public func resolveLocalDirectory(for source: MusicSource, password: String? = nil) throws -> URL {
        let trimmed = source.location.trimmingCharacters(in: .whitespacesAndNewlines)

        // Allow already-mounted local /Volumes/... paths directly
        if trimmed.hasPrefix("/") || trimmed.hasPrefix("~") {
            let expanded = NSString(string: trimmed).expandingTildeInPath
            return URL(fileURLWithPath: expanded, isDirectory: true)
        }

        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(),
              ["smb", "afp", "nfs", "cifs"].contains(scheme),
              url.host != nil else {
            throw SMBMountError.invalidURL(trimmed)
        }

        // Split share root (first path component) from optional deeper subpath
        let pathComponents = url.pathComponents.filter { $0 != "/" }
        let shareURL: URL
        let subpathComponents: [String]
        if let shareName = pathComponents.first {
            var comps = URLComponents(url: url, resolvingAgainstBaseURL: false)
            comps?.path = "/\(shareName)"
            shareURL = comps?.url ?? url
            subpathComponents = Array(pathComponents.dropFirst())
        } else {
            shareURL = url
            subpathComponents = []
        }

        let mountPoint = try mountShare(shareURL: shareURL, username: source.username, password: password)
        var finalURL = mountPoint
        for part in subpathComponents {
            finalURL.appendPathComponent(part, isDirectory: true)
        }
        return finalURL
    }

    private func mountShare(shareURL: URL, username: String?, password: String?) throws -> URL {
        var mountPoints: Unmanaged<CFArray>?
        let userCF = (username?.isEmpty == false) ? (username! as CFString) : nil
        let passCF = (password?.isEmpty == false) ? (password! as CFString) : nil

        let openOptions = NSMutableDictionary(dictionary: [
            kNAUIOptionKey: kNAUIOptionAllowUI
        ])
        let mountOptions = NSMutableDictionary(dictionary: [
            kNetFSMountAtMountDirKey: false
        ])

        let status = NetFSMountURLSync(
            shareURL as CFURL,
            nil,
            userCF,
            passCF,
            openOptions as CFMutableDictionary,
            mountOptions as CFMutableDictionary,
            &mountPoints
        )

        guard status == 0 else {
            throw SMBMountError.mountFailed(status: status, url: shareURL.absoluteString)
        }

        guard let cfArray = mountPoints?.takeRetainedValue() as? [String],
              let firstMount = cfArray.first else {
            throw SMBMountError.mountPointUnavailable
        }

        return URL(fileURLWithPath: firstMount, isDirectory: true)
    }
}
