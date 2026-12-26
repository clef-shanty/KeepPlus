import Foundation
#if canImport(SQLite3)
import SQLite3
#else
import CSQLite
#endif

protocol SQLValue {}
extension Int64: SQLValue {}
extension String: SQLValue {}
extension Bool: SQLValue {}

/// A thin layer over SQLite. Not safe for use from several threads at once: `NoteRepository` holds the lock.
final class Database {
    private var db: OpaquePointer?
    private var statements: [String: OpaquePointer] = [:]
    private var depth = 0

    init(path: String) throws {
        guard sqlite3_open(path, &db) == SQLITE_OK else {
            defer { sqlite3_close(db) }
            throw failure()
        }
        sqlite3_busy_timeout(db, 5000)
        try script("PRAGMA journal_mode = WAL; PRAGMA foreign_keys = ON;")
        try migrate()
    }

    deinit {
        statements.values.forEach { sqlite3_finalize($0) }
        sqlite3_close(db)
    }

    private func failure() -> Problem { Problem(String(cString: sqlite3_errmsg(db))) }

    private func script(_ sql: String) throws {
        guard sqlite3_exec(db, sql, nil, nil, nil) == SQLITE_OK else { throw failure() }
    }

    /// Rows inserted, changed or deleted since the database was opened.
    var totalChanges: Int { Int(sqlite3_total_changes(db)) }

    struct Row {
        fileprivate let statement: OpaquePointer
        func int(_ i: Int32) -> Int64 { sqlite3_column_int64(statement, i) }
        func bool(_ i: Int32) -> Bool { int(i) != 0 }
        func text(_ i: Int32) -> String { sqlite3_column_text(statement, i).map { String(cString: $0) } ?? "" }
        func optional(_ i: Int32) -> Int64? { sqlite3_column_type(statement, i) == SQLITE_NULL ? nil : int(i) }
    }

    func query<T>(_ sql: String, _ values: [SQLValue?] = [], _ read: (Row) -> T) throws -> [T] {
        var statement = statements[sql]
        if statement == nil {
            guard sqlite3_prepare_v2(db, sql, -1, &statement, nil) == SQLITE_OK else { throw failure() }
            statements[sql] = statement
        }
        let ready = statement!
        defer { sqlite3_reset(ready); sqlite3_clear_bindings(ready) }
        for (i, value) in values.enumerated() {
            let at = Int32(i + 1)
            switch value {
            case let n as Int64: sqlite3_bind_int64(ready, at, n)
            case let b as Bool: sqlite3_bind_int64(ready, at, b ? 1 : 0)
            // The last argument asks SQLite to make its own copy.
            case let s as String: sqlite3_bind_text(ready, at, s, -1, unsafeBitCast(-1, to: sqlite3_destructor_type.self))
            default: sqlite3_bind_null(ready, at)
            }
        }
        var rows: [T] = []
        while true {
            switch sqlite3_step(ready) {
            case SQLITE_ROW: rows.append(read(Row(statement: ready)))
            case SQLITE_DONE: return rows
            default: throw failure()
            }
        }
    }

    func run(_ sql: String, _ values: SQLValue?...) throws { _ = try query(sql, values) { _ in } }

    func insert(_ sql: String, _ values: SQLValue?...) throws -> Int64 {
        _ = try query(sql, values) { _ in }
        return sqlite3_last_insert_rowid(db)
    }

    /// All of `body` or none of it. Transactions may be nested; the outermost one decides.
    func transaction<T>(_ body: () throws -> T) throws -> T {
        if depth > 0 { return try body() }
        try script("BEGIN IMMEDIATE")
        depth += 1
        defer { depth -= 1 }
        do {
            let result = try body()
            try script("COMMIT")
            return result
        } catch {
            try? script("ROLLBACK")
            throw error
        }
    }

    // Tables. These match version 2 of the Android app's database.

    private func migrate() throws {
        let version = try query("PRAGMA user_version") { $0.int(0) }[0]
        guard version < 1 else { return }
        try transaction {
            try script("""
            CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL,
                isChecklist INTEGER NOT NULL, color TEXT NOT NULL, pinned INTEGER NOT NULL, archived INTEGER NOT NULL,
                trashedAt INTEGER, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, uid TEXT NOT NULL,
                reminderAt INTEGER, reminderRepeat TEXT NOT NULL, reminderNotified INTEGER, folderId INTEGER, extraMeta TEXT NOT NULL);
            CREATE UNIQUE INDEX index_notes_uid ON notes (uid);
            CREATE TABLE attachments (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                noteId INTEGER NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
                kind TEXT NOT NULL, name TEXT NOT NULL, file TEXT NOT NULL);
            CREATE INDEX index_attachments_noteId ON attachments (noteId);
            CREATE TABLE labels (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL);
            CREATE UNIQUE INDEX index_labels_name ON labels (name);
            CREATE TABLE note_labels (noteId INTEGER NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
                labelId INTEGER NOT NULL REFERENCES labels(id) ON DELETE CASCADE, PRIMARY KEY(noteId, labelId));
            CREATE INDEX index_note_labels_labelId ON note_labels (labelId);
            CREATE TABLE folders (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL,
                location TEXT NOT NULL, shared INTEGER NOT NULL);
            CREATE TABLE sync_state (folderId INTEGER NOT NULL, path TEXT NOT NULL, uid TEXT NOT NULL, fileHash TEXT NOT NULL,
                fileModified INTEGER NOT NULL, fileSize INTEGER NOT NULL, noteHash TEXT NOT NULL, "foreign" INTEGER NOT NULL,
                missing INTEGER NOT NULL, PRIMARY KEY(folderId, path));
            PRAGMA user_version = 1;
            """)
        }
    }
}
