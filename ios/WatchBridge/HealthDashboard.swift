import Foundation
import HealthKit
import Observation

extension Notification.Name {
    static let stepGoalChanged = Notification.Name("WatchBridgeStepGoalChanged")
}

struct HRBucket: Identifiable {
    var id: Date { start }
    let start: Date
    let min: Double
    let max: Double
    let avg: Double
}

struct StepBucket: Identifiable {
    var id: Date { date }
    let date: Date
    let steps: Double
}

enum SleepStage: String, CaseIterable, Identifiable {
    case awake = "Awake", rem = "REM", core = "Core", deep = "Deep", asleep = "Asleep"
    var id: String { rawValue }
}

struct SleepSegment: Identifiable {
    let id = UUID()
    let stage: SleepStage
    let start: Date
    let end: Date
    var duration: TimeInterval { end.timeIntervalSince(start) }
}

struct SleepNight: Identifiable {
    var id: Date { wakeDay }
    let wakeDay: Date
    let segments: [SleepSegment]
    let bedtime: Date
    let wake: Date
    let asleep: TimeInterval
    var inBedSpan: TimeInterval { wake.timeIntervalSince(bedtime) }
    var efficiency: Double { inBedSpan > 0 ? min(1, asleep / inBedSpan) : 0 }
    var hasStages: Bool { segments.contains { [.rem, .core, .deep].contains($0.stage) } }
    func total(_ stage: SleepStage) -> TimeInterval {
        segments.filter { $0.stage == stage }.reduce(0) { $0 + $1.duration }
    }
}

/// Reads heart rate, activity and sleep back from Apple Health for the charts.
@MainActor
@Observable
final class HealthDashboard {
    var day = Calendar.current.startOfDay(for: .now)

    // Heart
    var hrBuckets: [HRBucket] = []
    var hrMin: Int?
    var hrMax: Int?
    var hrAvg: Int?
    var hrResting: Int?
    var hrRestingEstimated = false
    var hrSamples = 0
    var hrWeek: [HRBucket] = []          // one bucket per day: daily min / avg / max

    // Activity
    var hourlySteps: [StepBucket] = []
    var weeklySteps: [StepBucket] = []
    var steps = 0
    var distanceKm = 0.0
    var activeKcal = 0
    var stepGoal = UserDefaults.standard.object(forKey: "stepGoal") as? Int ?? 10_000 {
        didSet {
            UserDefaults.standard.set(stepGoal, forKey: "stepGoal")
            NotificationCenter.default.post(name: .stepGoalChanged, object: nil)
        }
    }

    // Sleep
    var nights: [SleepNight] = []
    var sleepGoalHours = 8.0

    var lastUpdated: Date?
    var error: String?

    @ObservationIgnored private let store = HKHealthStore()
    @ObservationIgnored private var reloadTask: Task<Void, Never>?
    @ObservationIgnored private let cal = Calendar.current
    private static let bpm = HKUnit.count().unitDivided(by: .minute())

    var isToday: Bool { cal.isDateInToday(day) }
    var lastNight: SleepNight? { nights.last }
    var avgSleep: TimeInterval? {
        let recent = nights.suffix(7)
        return recent.isEmpty ? nil : recent.reduce(0) { $0 + $1.asleep } / Double(recent.count)
    }
    var avgWeeklySteps: Int {
        let days = weeklySteps.filter { $0.steps > 0 }
        return days.isEmpty ? 0 : Int(days.reduce(0) { $0 + $1.steps } / Double(days.count))
    }

    func shiftDay(_ by: Int) {
        guard let d = cal.date(byAdding: .day, value: by, to: day), d <= cal.startOfDay(for: .now) else { return }
        day = d
        scheduleReload(delay: 0)
    }

    /// Debounced reload (new data arrives in bursts).
    func scheduleReload(delay: Double = 2) {
        reloadTask?.cancel()
        reloadTask = Task {
            if delay > 0 { try? await Task.sleep(for: .seconds(delay)) }
            guard !Task.isCancelled else { return }
            await reload()
        }
    }

    func reload() async {
        guard HKHealthStore.isHealthDataAvailable() else { return }
        do {
            try await loadHeart()
            try await loadActivity()
            try await loadSleep()
            lastUpdated = .now
            error = nil
        } catch {
            self.error = error.localizedDescription
        }
    }

    // MARK: Heart

    private func loadHeart() async throws {
        let end = cal.date(byAdding: .day, value: 1, to: day)!
        let samples = try await quantitySamples(.heartRate, from: day, to: end)
        let values = samples.map { ($0.startDate, $0.quantity.doubleValue(for: Self.bpm)) }
        hrSamples = values.count

        // 10-minute buckets: band (min–max) + average line.
        var groups: [Date: [Double]] = [:]
        for (d, v) in values {
            let start = Date(timeIntervalSince1970: (d.timeIntervalSince1970 / 600).rounded(.down) * 600)
            groups[start, default: []].append(v)
        }
        hrBuckets = groups.map { HRBucket(start: $0.key, min: $0.value.min()!, max: $0.value.max()!,
                                          avg: $0.value.reduce(0, +) / Double($0.value.count)) }
            .sorted { $0.start < $1.start }

        let all = values.map(\.1)
        hrMin = all.min().map { Int($0) }
        hrMax = all.max().map { Int($0) }
        hrAvg = all.isEmpty ? nil : Int((all.reduce(0, +) / Double(all.count)).rounded())

        // Resting HR: Apple Health's value if any device wrote one, otherwise the
        // average of the lowest 10% of the day's readings.
        let resting = try await quantitySamples(.restingHeartRate, from: day, to: end)
        if let r = resting.last {
            hrResting = Int(r.quantity.doubleValue(for: Self.bpm)); hrRestingEstimated = false
        } else if all.count >= 20 {
            let low = all.sorted().prefix(max(1, all.count / 10))
            hrResting = Int((low.reduce(0, +) / Double(low.count)).rounded()); hrRestingEstimated = true
        } else {
            hrResting = nil
        }

        // Last 7 days: daily min / avg / max.
        let weekStart = cal.date(byAdding: .day, value: -6, to: day)!
        let coll = try await HKStatisticsCollectionQueryDescriptor(
            predicate: .quantitySample(type: HKQuantityType(.heartRate),
                                       predicate: HKQuery.predicateForSamples(withStart: weekStart, end: end)),
            options: [.discreteMin, .discreteMax, .discreteAverage],
            anchorDate: weekStart, intervalComponents: DateComponents(day: 1)
        ).result(for: store)
        var week: [HRBucket] = []
        coll.enumerateStatistics(from: weekStart, to: end) { s, _ in
            guard let mn = s.minimumQuantity(), let mx = s.maximumQuantity(), let av = s.averageQuantity() else { return }
            week.append(HRBucket(start: s.startDate, min: mn.doubleValue(for: Self.bpm),
                                 max: mx.doubleValue(for: Self.bpm), avg: av.doubleValue(for: Self.bpm)))
        }
        hrWeek = week
    }

    // MARK: Activity

    private func loadActivity() async throws {
        let end = cal.date(byAdding: .day, value: 1, to: day)!
        hourlySteps = try await buckets(.stepCount, unit: .count(), from: day, to: end, every: DateComponents(hour: 1))
        let weekStart = cal.date(byAdding: .day, value: -6, to: day)!
        weeklySteps = try await buckets(.stepCount, unit: .count(), from: weekStart, to: end, every: DateComponents(day: 1))
        steps = Int(hourlySteps.reduce(0) { $0 + $1.steps })
        distanceKm = try await sum(.distanceWalkingRunning, unit: .meterUnit(with: .kilo), from: day, to: end)
        activeKcal = Int(try await sum(.activeEnergyBurned, unit: .kilocalorie(), from: day, to: end))
    }

    // MARK: Sleep

    private func loadSleep() async throws {
        // 14 nights, each attributed to the day you woke up.
        let today = cal.startOfDay(for: .now)
        let from = cal.date(byAdding: .day, value: -14, to: today)!.addingTimeInterval(12 * 3600)
        let samples = try await HKSampleQueryDescriptor(
            predicates: [.categorySample(type: HKCategoryType(.sleepAnalysis),
                                         predicate: HKQuery.predicateForSamples(withStart: from, end: .now))],
            sortDescriptors: [SortDescriptor(\.startDate)]
        ).result(for: store)

        var byDay: [Date: [SleepSegment]] = [:]
        for s in samples {
            let stage: SleepStage
            switch HKCategoryValueSleepAnalysis(rawValue: s.value) {
            case .awake: stage = .awake
            case .asleepREM: stage = .rem
            case .asleepCore: stage = .core
            case .asleepDeep: stage = .deep
            case .asleepUnspecified: stage = .asleep
            default: continue   // "in bed" (e.g. iPhone sleep schedule) isn't sleep
            }
            byDay[cal.startOfDay(for: s.endDate), default: []]
                .append(SleepSegment(stage: stage, start: s.startDate, end: s.endDate))
        }

        nights = byDay.compactMap { day, segs in
            let sleep = segs.filter { $0.stage != .awake }
            guard let bed = sleep.map(\.start).min(), let wake = sleep.map(\.end).max() else { return nil }
            return SleepNight(wakeDay: day, segments: segs.sorted { $0.start < $1.start },
                              bedtime: bed, wake: wake, asleep: Self.unionLength(sleep))
        }
        .filter { $0.asleep >= 20 * 60 }
        .sorted { $0.wakeDay < $1.wakeDay }
    }

    /// Total time covered by possibly-overlapping segments (several sources may record the same night).
    private static func unionLength(_ segs: [SleepSegment]) -> TimeInterval {
        var total: TimeInterval = 0
        var cur: (Date, Date)?
        for s in segs.sorted(by: { $0.start < $1.start }) {
            if let c = cur, s.start <= c.1 { cur = (c.0, max(c.1, s.end)) }
            else { if let c = cur { total += c.1.timeIntervalSince(c.0) }; cur = (s.start, s.end) }
        }
        if let c = cur { total += c.1.timeIntervalSince(c.0) }
        return total
    }

    // MARK: Query helpers

    private func quantitySamples(_ id: HKQuantityTypeIdentifier, from: Date, to: Date) async throws -> [HKQuantitySample] {
        try await HKSampleQueryDescriptor(
            predicates: [.quantitySample(type: HKQuantityType(id),
                                         predicate: HKQuery.predicateForSamples(withStart: from, end: to))],
            sortDescriptors: [SortDescriptor(\.startDate)]
        ).result(for: store)
    }

    private func buckets(_ id: HKQuantityTypeIdentifier, unit: HKUnit, from: Date, to: Date,
                         every: DateComponents) async throws -> [StepBucket] {
        let coll = try await HKStatisticsCollectionQueryDescriptor(
            predicate: .quantitySample(type: HKQuantityType(id),
                                       predicate: HKQuery.predicateForSamples(withStart: from, end: to)),
            options: .cumulativeSum, anchorDate: from, intervalComponents: every
        ).result(for: store)
        var out: [StepBucket] = []
        coll.enumerateStatistics(from: from, to: to) { s, _ in
            out.append(StepBucket(date: s.startDate, steps: s.sumQuantity()?.doubleValue(for: unit) ?? 0))
        }
        return out
    }

    private func sum(_ id: HKQuantityTypeIdentifier, unit: HKUnit, from: Date, to: Date) async throws -> Double {
        let s = try await HKStatisticsQueryDescriptor(
            predicate: .quantitySample(type: HKQuantityType(id),
                                       predicate: HKQuery.predicateForSamples(withStart: from, end: to)),
            options: .cumulativeSum
        ).result(for: store)
        return s?.sumQuantity()?.doubleValue(for: unit) ?? 0
    }
}
