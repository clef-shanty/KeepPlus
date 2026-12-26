import Foundation

/// Checklists live in the note body as one `[ ] item` or `[x] item` per line, so links and
/// search work the same way for both kinds of note.
public enum Checklist {
    public struct Item: Equatable, Sendable {
        public var checked: Bool
        public var text: String
        public init(_ checked: Bool, _ text: String) { self.checked = checked; self.text = text }
    }

    public static func decode(_ body: String) -> [Item] {
        if body.isEmpty { return [] }
        return body.lines.map { line in
            if let text = line.dropping(prefix: "[x] ") { return Item(true, text) }
            return Item(false, line.dropping(prefix: "[ ] ") ?? line)
        }
    }

    public static func encode(_ items: [Item]) -> String {
        items.map { ($0.checked ? "[x] " : "[ ] ") + $0.text.lines.joined(separator: " ") }.joined(separator: "\n")
    }

    public static func toText(_ items: [Item]) -> String { items.map(\.text).joined(separator: "\n") }

    public static func fromText(_ text: String) -> [Item] { text.lines.filter { !$0.isBlank }.map { Item(false, $0) } }
}
