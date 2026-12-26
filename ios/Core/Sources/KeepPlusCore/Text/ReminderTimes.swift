import Foundation

public enum ReminderTimes {
    /// The first repeat after `now`. As in calendars, a month without that day is skipped.
    public static func next(after now: Int64, from at: Int64, repeating: Repeat, zone: TimeZone = .current) -> Int64? {
        let unit: Calendar.Component
        switch repeating {
        case .none: return nil
        case .daily: unit = .day
        case .weekly: unit = .weekOfYear
        case .monthly: unit = .month
        case .yearly: unit = .year
        }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        let start = Date(millis: at)
        let day = calendar.component(.day, from: start)
        var n = 1
        while let date = calendar.date(byAdding: unit, value: n, to: start) {
            if date.millis > now, unit == .day || unit == .weekOfYear || calendar.component(.day, from: date) == day {
                return date.millis
            }
            n += 1
        }
        return nil
    }
}

extension Date {
    public init(millis: Int64) { self.init(timeIntervalSince1970: Double(millis) / 1000) }
    public var millis: Int64 { Int64((timeIntervalSince1970 * 1000).rounded()) }
    public static var nowMillis: Int64 { Date().millis }
}
