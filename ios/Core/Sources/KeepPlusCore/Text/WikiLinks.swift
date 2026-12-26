import Foundation

/// A `[[target]]` or `[[target|alias]]` link found in note text.
public struct WikiLink: Equatable, Sendable {
    public let target: String
    public let alias: String?
    public let start: Int
    public let end: Int
    public var label: String { alias ?? target }
    public var range: NSRange { NSRange(location: start, length: end - start) }
}

/// An unfinished `[[query` just before the cursor.
public struct LinkQuery: Equatable, Sendable {
    public let start: Int
    public let end: Int
    public let text: String
}

/// Text as shown in reading mode, with the brackets hidden.
public struct RenderedText: Sendable {
    public struct Link: Sendable {
        public let range: NSRange
        public let link: WikiLink
    }
    struct Segment: Sendable { let shownStart: Int, sourceStart: Int, length: Int }

    public fileprivate(set) var text = ""
    public fileprivate(set) var links: [Link] = []
    fileprivate var segments: [Segment] = []

    /// Maps a position in `text` back to the matching position in the original source.
    public func toSource(_ offset: Int) -> Int {
        guard let s = segments.last(where: { $0.shownStart <= offset }) else { return 0 }
        return s.sourceStart + min(offset - s.shownStart, s.length)
    }
}

public enum WikiLinks {
    /// `![[file]]` embeds a file and is not a link.
    private static let link = Pattern(#"(?<!!)\[\[([^\[\]|\n]+)(?:\|([^\[\]\n]*))?\]\]"#)
    // Spelled out because `\s` covers more characters here than on Android, and titles must match on both.
    private static let reserved = Pattern(#"[\[\]| \t\n\x0B\f\r]+"#)

    public static func find(_ text: String) -> [WikiLink] {
        guard text.contains("[[") else { return [] }
        return link.all(in: text).filter { !$0[1].isBlank }.map {
            let alias = $0[2].trimmed
            return WikiLink(
                target: $0[1].trimmed, alias: alias.isEmpty ? nil : alias,
                start: $0.range.location, end: $0.range.location + $0.range.length
            )
        }
    }

    /// The form of a title that can be written inside `[[ ]]`.
    public static func targetFor(_ title: String) -> String { reserved.replace(in: title) { _ in " " }.trimmed }

    /// Titles and link targets match when their keys match: case and spacing are ignored.
    public static func key(_ title: String) -> String { targetFor(title).lowercased() }

    /// Points links at `old` to `new` instead, leaving aliases alone.
    public static func rename(_ text: String, from old: String, to new: String) -> String {
        let oldKey = key(old)
        let target = targetFor(new)
        guard !oldKey.isEmpty, !target.isEmpty, text.contains("[[") else { return text }
        return link.replace(in: text) {
            if key($0[1]) != oldKey { return $0[0] }
            return $0[2].isBlank ? "[[\(target)]]" : "[[\(target)|\($0[2])]]"
        }
    }

    public static func query(in text: String, at cursor: Int) -> LinkQuery? {
        let source = text.ns
        guard cursor >= 2, cursor <= source.length else { return nil }
        let open = source.range(of: "[[", options: [.literal, .backwards], range: NSRange(location: 0, length: cursor))
        guard open.location != NSNotFound else { return nil }
        let from = open.location + 2
        let query = source.substring(with: NSRange(location: from, length: cursor - from))
        guard !query.utf16.contains(where: { "[]|\n".utf16.contains($0) }) else { return nil }
        // Already closed further along: this is a finished link, not a query.
        let rest = NSRange(location: cursor, length: source.length - cursor)
        let next = source.rangeOfCharacter(from: CharacterSet(charactersIn: "[]\n"), options: .literal, range: rest)
        if next.location != NSNotFound, next.location + 2 <= source.length,
           source.substring(with: NSRange(location: next.location, length: 2)) == "]]" { return nil }
        return LinkQuery(start: open.location, end: cursor, text: query)
    }

    public static func link(in text: String, at cursor: Int) -> WikiLink? {
        find(text).first { cursor > $0.start && cursor <= $0.end }
    }

    public static func render(_ text: String) -> RenderedText {
        let source = text.ns
        var out = RenderedText()
        var shown = 0
        func copy(_ range: NSRange) {
            out.segments.append(.init(shownStart: shown, sourceStart: range.location, length: range.length))
            out.text += source.substring(with: range)
            shown += range.length
        }
        var at = 0
        for link in find(text) {
            copy(NSRange(location: at, length: link.start - at))
            var inside = NSRange(location: link.start + 2, length: link.end - link.start - 4)
            if link.alias != nil {
                let bar = source.range(of: "|", options: .literal, range: inside).location + 1
                inside = NSRange(location: bar, length: link.end - 2 - bar)
            }
            let label = source.range(of: link.label, options: .literal, range: inside)
            out.links.append(.init(range: NSRange(location: shown, length: label.length), link: link))
            copy(label)
            at = link.end
        }
        copy(NSRange(location: at, length: source.length - at))
        return out
    }

    /// The line around the first link to `title`, for the backlinks list.
    public static func snippet(_ plainText: String, title: String) -> String {
        let wanted = key(title)
        let line = plainText.lines.first { find($0).contains { key($0.target) == wanted } }
        return render((line ?? "").trimmed).text
    }
}
