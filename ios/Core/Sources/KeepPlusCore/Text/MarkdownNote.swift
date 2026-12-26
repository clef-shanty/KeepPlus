import Foundation

/// A note as a Markdown file: YAML front matter, the text, then one `![[file]]` line per attachment.
/// Sync, backup and import all use this one format. The Android app reads and writes the same one, so
/// a change here needs the same change in `MarkdownNote.kt`.
public struct MarkdownNote: Equatable, Sendable {
    public var uid: String?
    public var title: String
    /// As stored by the app, so checklists are in `Checklist` form.
    public var body: String
    public var isChecklist = false
    public var labels: [String] = []
    public var color: String?
    public var pinned = false
    public var archived = false
    public var trashedAt: Int64?
    public var reminderAt: Int64?
    public var repeating: String?
    public var createdAt: Int64?
    public var updatedAt: Int64?
    public var attachments: [String] = []
    /// Front matter written by other apps, kept word for word.
    public var extraMeta = ""

    init(uid: String? = nil, title: String, body: String) {
        self.uid = uid; self.title = title; self.body = body
    }

    /// `stem` is the file name without `.md`. The title is written out only when they differ.
    public func render(stem: String) -> String { render(stem: stem, forComparison: false) }

    /// Equal for two notes whose synced content is equal, wherever they are stored.
    func fingerprint() -> String {
        var copy = self
        copy.labels = labels.sorted()
        copy.attachments = attachments.unique().sorted()
        return sha256(Data(copy.render(stem: nil, forComparison: true).utf8))
    }

    private func render(stem: String?, forComparison: Bool) -> String {
        let taken = Set(Self.blocks(extraMeta.lines).map(\.key))
        var out = "---\n"
        func meta(_ key: String, _ value: String?) {
            if let value, !taken.contains(key) { out += "\(key): \(value)\n" }
        }
        if !forComparison { meta(Self.uidKey, uid) }
        meta("title", title == stem ? nil : Self.quote(title))
        if !forComparison {
            meta("created", createdAt.map(Self.date))
            meta("updated", updatedAt.map(Self.date))
        }
        meta("labels", labels.isEmpty ? nil : "[" + labels.map(Self.quote).joined(separator: ", ") + "]")
        meta("color", color)
        meta("checklist", isChecklist ? "true" : nil)
        meta("pinned", pinned ? "true" : nil)
        meta("archived", archived ? "true" : nil)
        meta("trashed", trashedAt.map(Self.date))
        meta("reminder", reminderAt.map(Self.date))
        meta("repeat", repeating)
        if !extraMeta.isEmpty { out += extraMeta.trimmingEnd(10) + "\n" }
        out += "---\n"
        let text = !isChecklist ? body :
            Checklist.decode(body).map { ($0.checked ? "- [x] " : "- [ ] ") + $0.text }.joined(separator: "\n")
        out += text.trimmingEnd(10) + "\n"
        if !attachments.isEmpty { out += "\n" }
        for a in attachments { out += "![[\(a)]]\n" }
        return out
    }

    // Reading

    private static let uidKey = "keepplus-id"
    private static let uidForm = Pattern("[0-9A-Za-z-]{8,64}")
    private static let task = Pattern(#"(?s)^\s*[-*+] \[([ xX])\] ?(.*)$"#)
    private static let wikiEmbed = Pattern(#"^\s*!\[\[([^\[\]|]+)(?:\|[^\]]*)?\]\]\s*$"#)
    private static let mdEmbed = Pattern(#"^\s*!\[[^\]]*\]\(<?([^()<>]+?)>?\)\s*$"#)

    public static func parse(_ source: String, stem: String) -> MarkdownNote {
        var lines = (source.dropping(prefix: "\u{FEFF}") ?? source)
            .replacingOccurrences(of: "\r\n", with: "\n", options: .literal).lines
        var meta: [Block] = []
        // The first line that starts with dashes has to be the closing one, or this is not front matter.
        if lines[0] == "---", let end = lines.dropFirst().firstIndex(where: { $0.dropping(prefix: "---") != nil }), lines[end] == "---" {
            meta = blocks(Array(lines[1..<end]))
            lines = Array(lines[(end + 1)...])
        }

        var known: [String: [String]] = [:]
        var extra = ""
        for block in meta {
            let only = block.values.count == 1 ? block.values[0] : nil
            let ok: Bool
            switch block.key {
            case uidKey: ok = only.map(uidForm.matchesAll) ?? false
            case "title", "labels", "color", "repeat": ok = true
            case "checklist", "pinned", "archived": ok = only == "true" || only == "false"
            case "created", "updated", "trashed", "reminder": ok = only.flatMap(time) != nil
            default: ok = false
            }
            if ok, known[block.key] == nil { known[block.key] = block.values } else { extra += block.raw }
        }
        func one(_ key: String) -> String? { known[key]?.first }

        var attachments: [String] = []
        lines = lines.filter { line in
            guard line.contains("![") else { return true }
            let path = wikiEmbed.first(in: line)?[1].trimmed
                ?? mdEmbed.first(in: line).map { $0[1].trimmed }.map { $0.removingPercentEncoding ?? $0 }
            guard let path, !path.contains("://"), MediaKind(path: path) != nil else { return true }
            attachments.append(path)
            return false
        }
        let filled = lines.filter { !$0.isBlank }
        // Files from other apps have no flag, so a file of nothing but tasks counts as a checklist.
        let isChecklist = one("checklist") == "true"
            || known[uidKey] == nil && !filled.isEmpty && filled.allSatisfy { task.first(in: $0) != nil }

        var note = MarkdownNote(uid: one(uidKey), title: one("title") ?? (known["title"] != nil ? "" : stem), body: "")
        note.isChecklist = isChecklist
        note.body = !isChecklist ? lines.joined(separator: "\n").trimmingEnd(10) : Checklist.encode(filled.map { line in
            if let m = task.first(in: line) { return .init(m[1] != " ", m[2]) }
            return .init(false, line.trimmed.dropping(prefix: "- ") ?? line.trimmed)
        })
        note.labels = (known["labels"] ?? meta.first { $0.key == "tags" }?.values ?? [])
            .map { $0.trimmed }.map { $0.dropping(prefix: "#") ?? $0 }.filter { !$0.isEmpty }.unique { $0.lowercased() }
        note.color = one("color")
        note.pinned = one("pinned") == "true"
        note.archived = one("archived") == "true"
        note.trashedAt = one("trashed").flatMap(time)
        note.reminderAt = one("reminder").flatMap(time)
        note.repeating = one("repeat")
        note.createdAt = one("created").flatMap(time)
        note.updatedAt = one("updated").flatMap(time)
        note.attachments = attachments.unique()
        note.extraMeta = extra
        return note
    }

    // File names

    private static let unsafe = Pattern(#"[\\/:*?"<>|#^\[\]\p{Cc}\s]+"#)

    /// A file name for `title` that every common file system, and Obsidian, accepts.
    static func stem(for title: String) -> String {
        let ends = CharacterSet(charactersIn: " .")
        let clean = unsafe.replace(in: title) { _ in " " }.trimmingCharacters(in: ends).ns
        var length = min(clean.length, 80)
        if length > 0, UTF16.isLeadSurrogate(clean.character(at: length - 1)) { length -= 1 }
        let cut = clean.substring(to: length).trimmingCharacters(in: ends)
        return cut.isEmpty ? "Untitled" : cut
    }

    /// Adds a number to `stem` until `free` accepts it.
    static func uniqueStem(_ stem: String, free: (String) -> Bool) -> String {
        if free(stem) { return stem }
        var n = 2
        while !free("\(stem) \(n)") { n += 1 }
        return "\(stem) \(n)"
    }

    // A small part of YAML: top-level keys with a plain, quoted, or list value.

    private struct Block { let key: String, raw: String, values: [String] }

    private static func blocks(_ meta: [String]) -> [Block] {
        var lines = meta[...]
        while lines.last == "" { lines.removeLast() }
        var groups: [[String]] = []
        for line in lines {
            let continues = line.isBlank || line.first!.isWhitespace || line.first == "-" || line.first == "#"
            if continues, !groups.isEmpty { groups[groups.count - 1].append(line) } else { groups.append([line]) }
        }
        return groups.map { lines in
            let parts = lines[0].split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false).map { String($0).trimmed }
            let inline = parts.count > 1 ? parts[1] : ""
            let values: [String]
            if let list = inline.dropping(prefix: "[") {
                values = items(list.hasSuffix("]") ? String(list.dropLast()) : list)
            } else if !inline.isEmpty {
                values = [unquote(inline)]
            } else {
                values = lines.dropFirst().compactMap { $0.trimmed.dropping(prefix: "- ") }.map { unquote($0.trimmed) }
            }
            return Block(key: parts[0], raw: lines.joined(separator: "\n") + "\n", values: values)
        }
    }

    private static let item = Pattern(#""(?:\\.|[^"\\])*"|'(?:''|[^'])*'|[^,]+"#)
    private static let escape = Pattern(#"\\(.)"#)

    private static func items(_ list: String) -> [String] {
        item.all(in: list).map { unquote($0[0].trimmed) }.filter { !$0.isEmpty }
    }

    private static func quote(_ text: String) -> String {
        let escaped = text.replacingOccurrences(of: "\\", with: "\\\\", options: .literal)
            .replacingOccurrences(of: "\"", with: "\\\"", options: .literal)
        return "\"" + escaped.lines.joined(separator: " ") + "\""
    }

    private static func unquote(_ text: String) -> String {
        guard text.count >= 2, let quote = text.first, quote == text.last else { return text }
        let inside = String(text.dropFirst().dropLast())
        switch quote {
        case "\"": return escape.replace(in: inside) { $0[1] }
        case "'": return inside.replacingOccurrences(of: "''", with: "'", options: .literal)
        default: return text
        }
    }

    // Dates

    private static func calendar(_ zone: TimeZone) -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        return calendar
    }

    private static func date(_ millis: Int64) -> String {
        let seconds = Int64((Double(millis) / 1000).rounded(.down))
        let c = calendar(TimeZone(secondsFromGMT: 0)!)
            .dateComponents([.year, .month, .day, .hour, .minute, .second], from: Date(timeIntervalSince1970: Double(seconds)))
        func pad(_ n: Int?, _ width: Int = 2) -> String {
            let text = String(n ?? 0)
            return String(repeating: "0", count: max(0, width - text.count)) + text
        }
        return "\(pad(c.year, 4))-\(pad(c.month))-\(pad(c.day))T\(pad(c.hour)):\(pad(c.minute)):\(pad(c.second))Z"
    }

    private static let timeForm = Pattern(
        #"^([0-9]{4})-([0-9]{2})-([0-9]{2})(?:[Tt]([0-9]{2}):([0-9]{2})(?::([0-9]{2})(?:\.([0-9]{1,9}))?)?([Zz]|[+-][0-9]{2}:[0-9]{2})?)?$"#)

    private static func time(_ text: String) -> Int64? {
        guard let m = timeForm.first(in: text) else { return nil }
        var zone = TimeZone.current
        if let offset = m.groups[8] {
            let digits = offset.split(whereSeparator: { "+-:".contains($0) }).compactMap { Int($0) }
            let seconds = digits.count == 2 ? digits[0] * 3600 + digits[1] * 60 : 0
            guard let fixed = TimeZone(secondsFromGMT: offset.hasPrefix("-") ? -seconds : seconds) else { return nil }
            zone = fixed
        }
        let calendar = calendar(zone)
        let parts = DateComponents(
            calendar: calendar, year: Int(m[1]), month: Int(m[2]), day: Int(m[3]),
            hour: Int(m[4]) ?? 0, minute: Int(m[5]) ?? 0, second: Int(m[6]) ?? 0
        )
        guard (1...12).contains(parts.month!), (1...31).contains(parts.day!), parts.hour! < 24, parts.minute! < 60, parts.second! < 60,
              let date = calendar.date(from: parts), calendar.component(.day, from: date) == parts.day else { return nil }
        let fraction = m.groups[7].flatMap { Double("0." + $0) } ?? 0
        return date.millis + Int64(fraction * 1000)
    }
}

extension Array {
    func unique<K: Hashable>(_ key: (Element) -> K) -> [Element] {
        var seen = Set<K>()
        return filter { seen.insert(key($0)).inserted }
    }
}

extension Array where Element: Hashable {
    func unique() -> [Element] { unique { $0 } }
}
