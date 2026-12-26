import Foundation
import Observation

/// Text in a field, with the cursor or selection.
public struct FieldText: Equatable, Sendable {
    public var text: String
    public var selection: NSRange

    /// The cursor goes to the end unless told otherwise.
    public init(_ text: String = "", cursor: Int? = nil) {
        self.text = text
        selection = NSRange(location: cursor ?? text.utf16.count, length: 0)
    }

    public init(_ text: String, selection: NSRange) { self.text = text; self.selection = selection }

    func replacing(_ range: NSRange, with new: String) -> FieldText {
        FieldText(text.ns.replacingCharacters(in: range, with: new), cursor: range.location + new.utf16.count)
    }
}

/// One open note. Saves as you type, and updates links elsewhere when the title changes.
@MainActor @Observable
public final class EditorModel: Identifiable {
    public enum Field: Hashable, Sendable { case title, body, item(Int) }

    public struct Item: Identifiable, Equatable, Sendable {
        public let id: Int
        public var checked: Bool
        public var value: FieldText
    }

    public nonisolated let noteId: Int64
    public private(set) var title = ""
    public private(set) var body = FieldText()
    public private(set) var isChecklist = false
    public private(set) var items: [Item] = []
    public private(set) var editing: Bool
    /// The field the cursor is in.
    public private(set) var activeField: Field?
    /// A field that should take focus as soon as it is on screen.
    public private(set) var focusRequest: Field?

    @ObservationIgnored private let repository: NoteRepository
    @ObservationIgnored private var nextItemId = 1
    @ObservationIgnored private var lastSaved: NoteText
    @ObservationIgnored private var visible = true
    @ObservationIgnored private var closed = false
    /// The title other notes' links currently use for this note.
    @ObservationIgnored private var linkedTitle = ""
    @ObservationIgnored private var saving: Task<Void, Never>?

    /// Nil if there is no such note.
    public init?(_ repository: NoteRepository, id: Int64, isNew: Bool = false) {
        guard let saved = repository.note(id)?.note else { return nil }
        self.repository = repository
        noteId = id
        editing = isNew
        lastSaved = NoteText(title: saved.title, body: saved.body, isChecklist: saved.isChecklist)
        show(saved)
        if isNew {
            if isChecklist, items.isEmpty { items = [newItem()] }
            focusRequest = isChecklist ? .item(items[0].id) : .body
            lastSaved = content
        }
        markBusy()
    }

    private func show(_ note: Note) {
        title = note.title
        linkedTitle = note.title
        isChecklist = note.isChecklist
        items = isChecklist ? Checklist.decode(note.body).map { newItem($0) } : []
        body = isChecklist ? FieldText() : FieldText(note.body)
    }

    private func newItem(_ item: Checklist.Item = .init(false, "")) -> Item {
        defer { nextItemId += 1 }
        return Item(id: nextItemId, checked: item.checked, value: FieldText(item.text))
    }

    private var plainItems: [Checklist.Item] { items.map { .init($0.checked, $0.value.text) } }
    private var content: NoteText {
        NoteText(title: title, body: isChecklist ? Checklist.encode(plainItems) : body.text, isChecklist: isChecklist)
    }

    public var shareText: String {
        [title, isChecklist ? Checklist.encode(plainItems) : WikiLinks.render(body.text).text].filter { !$0.isBlank }.joined(separator: "\n\n")
    }

    // Saving

    /// Call after every change to the text.
    private func changed() {
        markBusy()
        saving?.cancel()
        saving = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(400))
            if !Task.isCancelled { self?.save() }
        }
    }

    private func markBusy() { repository.setBusy(noteId, !closed && visible && (editing || content != lastSaved)) }

    private func save() {
        saving?.cancel()
        let now = content
        if now != lastSaved, repository.saveText(noteId, now) { lastSaved = now }
        markBusy()
    }

    /// Saves now, and moves links along if the title has changed.
    public func flush(closing: Bool = false) {
        if closed { return }
        save()
        let old = WikiLinks.key(linkedTitle)
        let new = WikiLinks.key(title)
        if new.isEmpty || new == old { return }
        // A half-typed title may briefly equal another note's. Moving links onto that note could not
        // be undone, so wait until the note is closed.
        if !closing, let titles = try? repository.snapshot().titles, let owner = titles[new], owner != noteId { return }
        let from = linkedTitle
        linkedTitle = title
        if !old.isEmpty { repository.renameLinks(noteId, from: from, to: title) }
    }

    /// The screen came into view, or went out of it.
    public func setVisible(_ on: Bool) {
        if !on { flush() }
        visible = on
        markBusy()
    }

    /// The note was left for good.
    public func close() {
        flush(closing: true)
        closed = true
        saving?.cancel()
        markBusy()
        repository.discardIfBlank(noteId)
    }

    /// Picks up a change from a sync, unless there is unsaved typing here.
    public func reload() {
        guard !closed, content == lastSaved, let latest = repository.note(noteId)?.note else { return }
        show(latest)
        lastSaved = content
    }

    /// Links to a title changed in the saved notes, so change them in the text held here too.
    public func linksRenamed(from old: String, to new: String) {
        if closed { return }
        func renamed(_ value: FieldText) -> FieldText {
            let text = WikiLinks.rename(value.text, from: old, to: new)
            return text == value.text ? value : FieldText(text, cursor: min(value.selection.location, text.utf16.count))
        }
        body = renamed(body)
        for i in items.indices { items[i].value = renamed(items[i].value) }
        changed()
    }

    // Editing

    private var firstField: Field? { isChecklist ? items.first { !$0.checked }.map { .item($0.id) } : .body }

    private func update(_ field: Field, _ change: (FieldText) -> FieldText) {
        switch field {
        case .title: break
        case .body: body = change(body)
        case .item(let id): if let i = items.firstIndex(where: { $0.id == id }) { items[i].value = change(items[i].value) }
        }
        changed()
    }

    public func changeTitle(_ text: String) {
        title = clean(text).lines.joined(separator: " ")
        changed()
    }

    public func changeBody(_ value: FieldText) {
        update(.body) { _ in value.text.contains("\r") || value.text.contains("\r\n") ? FieldText(clean(value.text)) : value }
    }

    /// Text pasted from Windows apps ends its lines differently.
    private func clean(_ text: String) -> String {
        text.replacingOccurrences(of: "\r\n", with: "\n", options: .literal).replacingOccurrences(of: "\r", with: "\n", options: .literal)
    }

    /// A line break in an item starts a new item, for typing and for pasting lists alike.
    public func changeItem(_ id: Int, _ value: FieldText) {
        let lines = clean(value.text).lines
        guard lines.count > 1 else { return update(.item(id)) { _ in value } }
        guard let at = items.firstIndex(where: { $0.id == id }) else { return }
        var added = lines.dropFirst().map { newItem(.init(items[at].checked, $0)) }
        // What is after the cursor moves down with it.
        for i in added.indices { added[i].value.selection = NSRange(location: 0, length: 0) }
        items[at].value = FieldText(lines[0])
        items.insert(contentsOf: added, at: at + 1)
        focusRequest = .item(added.last!.id)
        changed()
    }

    public func toggleEditing() {
        editing.toggle()
        activeField = nil
        focusRequest = editing ? firstField : nil
        markBusy()
    }

    /// Moves from the title to the text below it.
    public func leaveTitle() {
        editing = true
        focusRequest = firstField
        markBusy()
    }

    public func startEditing(_ field: Field, cursor: Int) {
        editing = true
        update(field) { FieldText($0.text, cursor: min(cursor, $0.text.utf16.count)) }
        focusRequest = field
    }

    public func focused(_ field: Field) {
        if activeField != field { activeField = field }
        if focusRequest == field { focusRequest = nil }
    }

    public func checkItem(_ id: Int, _ checked: Bool) {
        guard let i = items.firstIndex(where: { $0.id == id }) else { return }
        items[i].checked = checked
        changed()
    }

    public func addItem() {
        let item = newItem()
        editing = true
        items.append(item)
        focusRequest = .item(item.id)
        changed()
    }

    public func removeItem(_ id: Int) {
        let open = items.filter { !$0.checked }
        let at = open.firstIndex { $0.id == id } ?? 0
        items.removeAll { $0.id == id }
        if activeField == .item(id) {
            activeField = nil
            focusRequest = at > 0 ? .item(open[at - 1].id) : nil
        }
        changed()
    }

    public func toggleChecklist() {
        if isChecklist {
            body = FieldText(Checklist.toText(plainItems))
        } else {
            items = Checklist.fromText(body.text).map { newItem($0) }
            if items.isEmpty { items = [newItem()] }
        }
        isChecklist.toggle()
        activeField = nil
        if editing { focusRequest = isChecklist ? .item(items.last!.id) : .body }
        changed()
    }

    // Links

    private var activeValue: FieldText? {
        guard editing else { return nil }
        switch activeField {
        case .body: return body
        case .item(let id): return items.first { $0.id == id }?.value
        case .title, nil: return nil
        }
    }

    public var linkQuery: LinkQuery? {
        activeValue.flatMap { $0.selection.length == 0 ? WikiLinks.query(in: $0.text, at: $0.selection.location) : nil }
    }

    public var linkAtCursor: WikiLink? {
        activeValue.flatMap { $0.selection.length == 0 ? WikiLinks.link(in: $0.text, at: $0.selection.location) : nil }
    }

    /// Titles that match an unfinished link, best matches first.
    public func suggestions(_ notes: [FullNote], _ query: String) -> [String] {
        let key = WikiLinks.key(query)
        let found = notes.map(\.note).filter { $0.id != noteId && $0.trashedAt == nil }
            .map { WikiLinks.targetFor($0.title) }
            .filter { !$0.isEmpty && (key.isEmpty || $0.lowercased().contains(key)) }
            .unique { $0.lowercased() }
        let starts = found.filter { $0.lowercased().hasPrefix(key) }
        return Array((starts + found.filter { !$0.lowercased().hasPrefix(key) }).prefix(4))
    }

    public func completeLink(_ target: String) {
        guard let query = linkQuery, let field = activeField else { return }
        update(field) { $0.replacing(NSRange(location: query.start, length: query.end - query.start), with: "[[\(WikiLinks.targetFor(target))]]") }
    }

    /// Starts a link at the cursor, or turns the selected words into one.
    public func insertLink() {
        let last = items.last { !$0.checked }.map { Field.item($0.id) }
        let wanted = activeField == .title ? nil : activeField
        guard let field = wanted ?? (isChecklist ? last : .body) else { return }
        editing = true
        update(field) {
            let target = WikiLinks.targetFor($0.text.ns.substring(with: $0.selection))
            return $0.replacing($0.selection, with: target.isEmpty ? "[[" : "[[\(target)]]")
        }
        if activeField != field { focusRequest = field }
    }

    /// Notes whose links lead here.
    public func backlinks(_ all: Snapshot) -> [Note] {
        let key = WikiLinks.key(title)
        if key.isEmpty { return [] }
        if let owner = all.titles[key], owner != noteId { return [] }
        return all.notes.map(\.note).filter { other in
            other.id != noteId && other.trashedAt == nil && WikiLinks.find(other.body).contains { WikiLinks.key($0.target) == key }
        }
    }

    /// The note a link leads to, created if there is none yet. Nil if it leads here.
    public func follow(_ target: String) -> (id: Int64, created: Bool)? {
        flush()
        guard let found = repository.openOrCreate(target), found.id != noteId else { return nil }
        return found
    }
}
