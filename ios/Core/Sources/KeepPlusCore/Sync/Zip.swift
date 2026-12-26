import Foundation
#if canImport(zlib)
import zlib
#else
import CZlib
#endif

// Just enough of the ZIP format for backups: no encryption and no ZIP64, so at most 4 GB and 65,535 files.

private func checksum(_ data: Data) -> UInt32 {
    data.withUnsafeBytes { bytes in
        var crc = crc32(0, nil, 0)
        var at = 0
        while at < bytes.count {
            let n = min(bytes.count - at, 1 << 30)
            crc = crc32(crc, bytes.bindMemory(to: Bytef.self).baseAddress! + at, uInt(n))
            at += n
        }
        return UInt32(crc)
    }
}

private extension Data {
    mutating func add16(_ n: Int) { append(contentsOf: [UInt8(n & 255), UInt8(n >> 8 & 255)]) }
    mutating func add32(_ n: Int) { add16(n & 0xFFFF); add16(n >> 16 & 0xFFFF) }
}

/// Files are stored without compression: photos and recordings are compressed already, and text is small.
final class ZipWriter {
    private let out: FileHandle
    private var directory = Data()
    private var count = 0
    private var offset = 0

    init(_ url: URL) throws {
        try Data().write(to: url)
        out = try FileHandle(forWritingTo: url)
    }

    func add(_ name: String, _ data: Data, modified: Int64) throws {
        let bytes = Data(name.utf8)
        guard offset + data.count + directory.count + bytes.count + 1000 < Int(UInt32.max), count < 65_535 else {
            throw Problem("There is too much to fit in one ZIP file")
        }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .current
        let t = calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: Date(millis: modified))
        let year = min(max(t.year! - 1980, 0), 127)

        var common = Data()
        common.add16(20) // Version needed
        common.add16(0x800) // Names are UTF-8
        common.add16(0) // Not compressed
        common.add16(t.hour! << 11 | t.minute! << 5 | t.second! / 2)
        common.add16(year << 9 | t.month! << 5 | t.day!)
        common.add32(Int(checksum(data)))
        common.add32(data.count)
        common.add32(data.count)
        common.add16(bytes.count)
        common.add16(0) // Extra field

        try out.write(contentsOf: Data([0x50, 0x4B, 3, 4]) + common + bytes)
        try out.write(contentsOf: data)

        directory += Data([0x50, 0x4B, 1, 2, 20, 0]) + common
        directory += Data(count: 10) // Comment, disk, attributes
        directory.add32(offset)
        directory += bytes
        offset += 30 + bytes.count + data.count
        count += 1
    }

    func finish() throws {
        var end = Data([0x50, 0x4B, 5, 6, 0, 0, 0, 0])
        end.add16(count)
        end.add16(count)
        end.add32(directory.count)
        end.add32(offset)
        end.add16(0)
        try out.write(contentsOf: directory + end)
        try out.close()
    }
}

/// Reads any ordinary ZIP. The contents are not trusted: every position is checked before use.
final class ZipReader {
    struct Entry {
        let name: String
        /// Nil if the ZIP does not say.
        let modified: Int64?
        fileprivate let method: Int, flags: Int, crc: UInt32, packedSize: Int, offset: Int
    }

    private static let damaged = Problem("The ZIP file is damaged or of a kind KeepPlus can't read")
    private let data: Data
    let entries: [Entry]

    init(_ url: URL) throws {
        let data = try Data(contentsOf: url, options: .mappedIfSafe)
        self.data = data
        func number(_ at: Int, _ size: Int) throws -> Int { try Self.number(data, at, size) }

        // The end record is last, apart from a comment of at most 65,535 bytes.
        var end = data.count - 22
        let stop = max(0, end - 65_535)
        while end >= stop, try number(end, 4) != 0x0605_4B50 { end -= 1 }
        guard end >= stop else { throw Self.damaged }

        var at = try number(end + 16, 4)
        var found: [Entry] = []
        for _ in 0..<(try number(end + 10, 2)) {
            guard try number(at, 4) == 0x0201_4B50 else { throw Self.damaged }
            let nameEnd = at + 46 + (try number(at + 28, 2))
            guard nameEnd <= data.count else { throw Self.damaged }
            let bytes = data[(at + 46)..<nameEnd]
            let date = try number(at + 14, 2), time = try number(at + 12, 2)
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = .current
            let modified = date == 0 ? nil : calendar.date(from: DateComponents(
                year: 1980 + date >> 9, month: date >> 5 & 15, day: date & 31, hour: time >> 11, minute: time >> 5 & 63, second: (time & 31) * 2
            ))
            found.append(Entry(
                name: String(data: bytes, encoding: .utf8) ?? String(data: bytes, encoding: .isoLatin1) ?? "", modified: modified?.millis,
                method: try number(at + 10, 2), flags: try number(at + 8, 2), crc: UInt32(try number(at + 16, 4)),
                packedSize: try number(at + 20, 4), offset: try number(at + 42, 4)
            ))
            at = nameEnd + (try number(at + 30, 2)) + (try number(at + 32, 2))
        }
        entries = found
    }

    private static func number(_ data: Data, _ at: Int, _ size: Int) throws -> Int {
        guard at >= 0, at + size <= data.count else { throw damaged }
        return (0..<size).reduce(0) { $0 | Int(data[at + $1]) << ($1 * 8) }
    }

    /// Hands over the contents piece by piece. `take` returns false to stop early.
    private func unpack(_ entry: Entry, _ take: (Data) throws -> Bool) throws {
        guard entry.flags & 1 == 0, try Self.number(data, entry.offset, 4) == 0x0403_4B50 else { throw Self.damaged }
        let start = entry.offset + 30 + (try Self.number(data, entry.offset + 26, 2)) + (try Self.number(data, entry.offset + 28, 2))
        guard start + entry.packedSize <= data.count else { throw Self.damaged }
        var crc = crc32(0, nil, 0)
        func give(_ piece: Data) throws -> Bool {
            piece.withUnsafeBytes { crc = crc32(crc, $0.bindMemory(to: Bytef.self).baseAddress, uInt($0.count)) }
            return try take(piece)
        }
        let piece = 64 * 1024
        let packed = stride(from: start, to: start + entry.packedSize, by: piece).lazy.map { [data] in
            data.subdata(in: $0..<min($0 + piece, start + entry.packedSize))
        }

        if entry.method == 0 {
            for part in packed where !part.isEmpty { if try !give(part) { return } }
        } else if entry.method == 8 {
            var stream = z_stream()
            // Negative: the data has no zlib header.
            guard inflateInit2_(&stream, -MAX_WBITS, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size)) == Z_OK else { throw Self.damaged }
            defer { inflateEnd(&stream) }
            var buffer = [UInt8](repeating: 0, count: piece)
            var status = Z_OK
            for var part in packed where status != Z_STREAM_END {
                let more = try part.withUnsafeMutableBytes { input -> Bool in
                    stream.next_in = input.bindMemory(to: Bytef.self).baseAddress
                    stream.avail_in = uInt(input.count)
                    repeat {
                        let made = buffer.withUnsafeMutableBufferPointer { output -> Int in
                            stream.next_out = output.baseAddress
                            stream.avail_out = uInt(piece)
                            status = inflate(&stream, Z_NO_FLUSH)
                            return piece - Int(stream.avail_out)
                        }
                        guard status == Z_OK || status == Z_STREAM_END || status == Z_BUF_ERROR else { throw Self.damaged }
                        if made > 0, try !give(Data(buffer[0..<made])) { return false }
                    } while status != Z_STREAM_END && (stream.avail_in > 0 || stream.avail_out == 0)
                    return true
                }
                if !more { return }
            }
            guard status == Z_STREAM_END else { throw Self.damaged }
        } else {
            throw Self.damaged
        }
        guard UInt32(crc) == entry.crc else { throw Self.damaged }
    }

    /// Nil if there is more than `limit`.
    func read(_ entry: Entry, limit: Int) throws -> Data? {
        var all = Data()
        try unpack(entry) { all.append($0); return all.count <= limit }
        return all.count <= limit ? all : nil
    }

    func extract(_ entry: Entry, to url: URL) throws {
        try Data().write(to: url)
        let out = try FileHandle(forWritingTo: url)
        defer { try? out.close() }
        try unpack(entry) { try out.write(contentsOf: $0); return true }
    }
}
