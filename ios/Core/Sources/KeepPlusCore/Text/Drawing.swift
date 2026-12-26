import Foundation

public struct PenPoint: Equatable, Sendable {
    public var x: Int
    public var y: Int
    public init(_ x: Int, _ y: Int) { self.x = x; self.y = y }
}

/// One pen line. `color` is 0xRRGGBB.
public struct PenStroke: Equatable, Sendable {
    public var color: Int
    public var width: Int
    public var points: [PenPoint]

    public init(color: Int, width: Int, points: [PenPoint]) {
        self.color = color; self.width = width; self.points = points
    }

    /// Whether an eraser at this point rubs the line out.
    public func touches(_ at: PenPoint) -> Bool {
        let reach = Double(width) / 2 + 14
        func distance(_ a: PenPoint, _ b: PenPoint) -> Double {
            let dx = Double(b.x - a.x), dy = Double(b.y - a.y)
            let px = Double(at.x - a.x), py = Double(at.y - a.y)
            let length = dx * dx + dy * dy
            let t = length == 0 ? 0 : min(max((px * dx + py * dy) / length, 0), 1)
            return hypot(px - t * dx, py - t * dy)
        }
        if points.count == 1 { return distance(points[0], points[0]) < reach }
        return zip(points, points.dropFirst()).contains { distance($0, $1) < reach }
    }
}

/// A drawing, stored as plain SVG so other apps can show it and this one can edit it again.
public struct Drawing: Equatable, Sendable {
    /// Drawings are this many units wide, whatever the screen.
    public static let standardWidth = 1000

    public var width: Int
    public var height: Int
    public var strokes: [PenStroke]

    public init(width: Int, height: Int, strokes: [PenStroke]) {
        self.width = width; self.height = height; self.strokes = strokes
    }

    public func toSVG() -> String {
        var out = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 \(width) \(height)\">\n"
        out += "<rect width=\"\(width)\" height=\"\(height)\" fill=\"#ffffff\"/>\n"
        out += "<g fill=\"none\" stroke-linecap=\"round\" stroke-linejoin=\"round\">\n"
        for s in strokes {
            // Repeating the first point makes a single tap show up as a dot.
            let points = (s.points.prefix(1) + s.points).map { "\($0.x),\($0.y)" }.joined(separator: " ")
            let hex = String(s.color & 0xFFFFFF, radix: 16)
            let color = String(repeating: "0", count: 6 - hex.count) + hex
            out += "<polyline points=\"\(points)\" stroke=\"#\(color)\" stroke-width=\"\(s.width)\"/>\n"
        }
        return out + "</g>\n</svg>\n"
    }

    private static let view = Pattern(#"viewBox="0 0 ([0-9]{1,5}) ([0-9]{1,5})""#)
    private static let line = Pattern(##"<polyline points="([-0-9, ]*)" stroke="#([0-9a-f]{6})" stroke-width="([0-9]{1,4})"/>"##)

    /// Nil if the SVG was not made by KeepPlus.
    public static func parse(_ svg: String) -> Drawing? {
        guard let box = view.first(in: svg), let w = Int(box[1]), let h = Int(box[2]), w > 0, h > 0,
              svg.contains("stroke-linecap=\"round\" stroke-linejoin=\"round\">") else { return nil }
        let strokes = line.all(in: svg).compactMap { m -> PenStroke? in
            let numbers = m[1].split(whereSeparator: { $0 == " " || $0 == "," }).compactMap { Int($0) }.dropFirst(2).map { $0 }
            let points = stride(from: 0, to: numbers.count - 1, by: 2).map { PenPoint(numbers[$0], numbers[$0 + 1]) }
            return points.isEmpty ? nil : PenStroke(color: Int(m[2], radix: 16)!, width: Int(m[3])!, points: points)
        }
        return Drawing(width: w, height: h, strokes: strokes)
    }
}
