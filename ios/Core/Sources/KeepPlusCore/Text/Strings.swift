import Foundation

// Positions in text are UTF-16 offsets throughout, as in UITextView and in the Android app.

extension String {
    var ns: NSString { self as NSString }
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
    public var isBlank: Bool { allSatisfy(\.isWhitespace) }

    /// Split at line feeds only. Swift's own splitting treats "\r\n" as one character.
    public var lines: [String] {
        utf8.split(separator: 10, omittingEmptySubsequences: false).map { String(Substring($0)) }
    }

    /// Like `hasPrefix`, but not confused by a combining mark after the prefix.
    func dropping(prefix: String) -> String? {
        guard utf8.starts(with: prefix.utf8) else { return nil }
        return String(Substring(utf8.dropFirst(prefix.utf8.count)))
    }

    func trimmingEnd(_ byte: UInt8) -> String {
        var bytes = utf8[...]
        while bytes.last == byte { bytes = bytes.dropLast() }
        return String(Substring(bytes))
    }

    /// The part after the last dot, or nothing if there is no dot.
    var fileExtension: String { lastIndex(of: ".").map { String(self[index(after: $0)...]) } ?? "" }
    var lastPathPart: String { lastIndex(of: "/").map { String(self[index(after: $0)...]) } ?? self }
}

struct Match {
    let range: NSRange
    let groups: [String?]
    subscript(_ group: Int) -> String { groups[group] ?? "" }
}

struct Pattern: @unchecked Sendable {
    private let regex: NSRegularExpression

    init(_ pattern: String) { regex = try! NSRegularExpression(pattern: pattern) }

    func all(in text: String) -> [Match] {
        let source = text.ns
        return regex.matches(in: text, range: NSRange(location: 0, length: source.length)).map { result in
            Match(range: result.range, groups: (0..<result.numberOfRanges).map {
                let r = result.range(at: $0)
                return r.location == NSNotFound ? nil : source.substring(with: r)
            })
        }
    }

    func first(in text: String) -> Match? { all(in: text).first }

    func matchesAll(of text: String) -> Bool {
        all(in: text).contains { $0.range == NSRange(location: 0, length: text.utf16.count) }
    }

    func replace(in text: String, _ with: (Match) -> String) -> String {
        let source = text.ns
        var out = ""
        var at = 0
        for match in all(in: text) {
            out += source.substring(with: NSRange(location: at, length: match.range.location - at))
            out += with(match)
            at = match.range.location + match.range.length
        }
        return at == 0 ? text : out + source.substring(from: at)
    }
}
