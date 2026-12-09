import Foundation

public struct FolderNode: Identifiable, Hashable, Sendable {
    public let id: String
    public let sourceID: UUID
    public let name: String
    public let relativePath: String
    public var directTracks: [Track]
    public var subfolders: [FolderNode]

    public init(
        sourceID: UUID,
        name: String,
        relativePath: String,
        directTracks: [Track] = [],
        subfolders: [FolderNode] = []
    ) {
        let normalized = relativePath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        self.id = "\(sourceID.uuidString)::\(normalized)"
        self.sourceID = sourceID
        self.name = name
        self.relativePath = normalized
        self.directTracks = directTracks
        self.subfolders = subfolders
    }

    public var directTrackCount: Int {
        directTracks.count
    }

    public var totalTrackCount: Int {
        directTracks.count + subfolders.reduce(0) { $0 + $1.totalTrackCount }
    }

    public var allTracksRecursive: [Track] {
        var result = directTracks
        for child in subfolders {
            result.append(contentsOf: child.allTracksRecursive)
        }
        return result
    }

    /// Returns `nil` when empty so SwiftUI `OutlineGroup` / `List(children:)` omits disclosure arrows on leaf folders.
    public var childrenOrNil: [FolderNode]? {
        subfolders.isEmpty ? nil : subfolders
    }

    public func findNode(id targetID: String) -> FolderNode? {
        if id == targetID { return self }
        for child in subfolders {
            if let found = child.findNode(id: targetID) {
                return found
            }
        }
        return nil
    }
}

public enum FolderTreeBuilder {
    /// Builds a sorted hierarchical `FolderNode` tree from a flat list of tracks belonging to a source.
    public static func buildTree(source: MusicSource, tracks: [Track]) -> FolderNode {
        final class MutableNode {
            let name: String
            let relativePath: String
            var tracks: [Track] = []
            var children: [String: MutableNode] = [:]

            init(name: String, relativePath: String) {
                self.name = name
                self.relativePath = relativePath
            }
        }

        let root = MutableNode(name: source.name, relativePath: "")

        for track in tracks {
            let folderPath = track.relativeFolderPath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            if folderPath.isEmpty {
                root.tracks.append(track)
                continue
            }

            let segments = folderPath.split(separator: "/").map(String.init)
            var current = root
            var currentPath = ""

            for segment in segments {
                currentPath = currentPath.isEmpty ? segment : "\(currentPath)/\(segment)"
                if let existing = current.children[segment] {
                    current = existing
                } else {
                    let next = MutableNode(name: segment, relativePath: currentPath)
                    current.children[segment] = next
                    current = next
                }
            }
            current.tracks.append(track)
        }

        func freeze(_ node: MutableNode) -> FolderNode {
            let sortedTracks = node.tracks.sorted { lhs, rhs in
                if let lNum = lhs.trackNumber, let rNum = rhs.trackNumber, lNum != rNum {
                    return lNum < rNum
                }
                return lhs.fileName.localizedStandardCompare(rhs.fileName) == .orderedAscending
            }
            let sortedChildren = node.children.values
                .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
                .map(freeze)
            return FolderNode(
                sourceID: source.id,
                name: node.name,
                relativePath: node.relativePath,
                directTracks: sortedTracks,
                subfolders: sortedChildren
            )
        }

        return freeze(root)
    }
}
