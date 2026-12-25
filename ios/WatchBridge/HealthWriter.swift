import Foundation
import HealthKit
import UIKit

/// Buffers samples from the watch and saves them to Apple Health in batches.
/// A message is acknowledged to the watch only after it's safely saved, so
/// nothing is lost while the iPhone is locked (HealthKit is unavailable then).
final class HealthWriter {
    var onSaved: ((Int64) -> Void)?
    var onPendingChanged: ((Int) -> Void)?
    var onError: ((String?) -> Void)?
    var onFlushed: (() -> Void)?

    private let store = HKHealthStore()
    private var pending: [(id: Int64?, sample: HKSample?)] = []
    private var saving = false
    private var flushScheduled = false
    private var lastLiveWrite = Date.distantPast
    private let device = HKDevice(name: "OnePlus Watch 2R", manufacturer: "OnePlus", model: "Watch 2R",
                                  hardwareVersion: nil, firmwareVersion: nil, softwareVersion: nil,
                                  localIdentifier: nil, udiDeviceIdentifier: nil)

    private static let types: Set<HKSampleType> = [
        HKQuantityType(.heartRate),
        HKQuantityType(.stepCount),
        HKQuantityType(.activeEnergyBurned),
        HKQuantityType(.distanceWalkingRunning),
        HKCategoryType(.sleepAnalysis),
    ]

    init() {
        NotificationCenter.default.addObserver(
            forName: UIApplication.protectedDataDidBecomeAvailableNotification,
            object: nil, queue: .main
        ) { [weak self] _ in self?.flush() }
    }

    func requestAuthorization() async throws {
        guard HKHealthStore.isHealthDataAvailable() else { return }
        var read: Set<HKObjectType> = Set(Self.types)
        read.insert(HKQuantityType(.restingHeartRate))
        try await store.requestAuthorization(toShare: Self.types, read: read)
    }

    /// Persisted message from the watch (has an id; acknowledged after saving).
    func ingest(_ m: [String: Any]) {
        let id = (m["id"] as? NSNumber)?.int64Value
        pending.append((id, sample(from: m)))
        onPendingChanged?(pending.count)
        scheduleFlush()
    }

    /// Live heart rate (no id). Saved at most every 5 seconds.
    func ingestLive(_ m: [String: Any]) {
        guard Date().timeIntervalSince(lastLiveWrite) >= 5, let s = sample(from: m) else { return }
        lastLiveWrite = Date()
        pending.append((nil, s))
        scheduleFlush()
    }

    private func sample(from m: [String: Any]) -> HKSample? {
        func num(_ k: String) -> Double? { (m[k] as? NSNumber)?.doubleValue }
        func date(_ k: String) -> Date? { num(k).map { Date(timeIntervalSince1970: $0 / 1000) } }

        var meta: [String: Any] = [:]
        if let id = (m["id"] as? NSNumber)?.int64Value {
            // HealthKit de-duplicates on this key, so resent messages never create duplicates.
            meta[HKMetadataKeySyncIdentifier] = "watchbridge-\(m["src"] as? String ?? "0")-\(id)"
            meta[HKMetadataKeySyncVersion] = 1
        }

        func quantity(_ id: HKQuantityTypeIdentifier, _ unit: HKUnit) -> HKSample? {
            guard let v = num("v"), let s = date("s"), let e = date("e") else { return nil }
            return HKQuantitySample(type: HKQuantityType(id), quantity: HKQuantity(unit: unit, doubleValue: v),
                                    start: s, end: max(s, e), device: device, metadata: meta)
        }

        switch m["t"] as? String {
        case "hr":
            guard let v = num("v"), let ts = date("ts") else { return nil }
            return HKQuantitySample(type: HKQuantityType(.heartRate),
                                    quantity: HKQuantity(unit: .count().unitDivided(by: .minute()), doubleValue: v),
                                    start: ts, end: ts, device: device, metadata: meta)
        case "steps": return quantity(.stepCount, .count())
        case "cal":   return quantity(.activeEnergyBurned, .kilocalorie())
        case "dist":  return quantity(.distanceWalkingRunning, .meter())
        case "sleep":
            guard let s = date("s"), let e = date("e"), e > s else { return nil }
            return HKCategorySample(type: HKCategoryType(.sleepAnalysis),
                                    value: HKCategoryValueSleepAnalysis.asleepUnspecified.rawValue,
                                    start: s, end: e, device: device, metadata: meta)
        default:
            return nil
        }
    }

    private func scheduleFlush() {
        guard !flushScheduled else { return }
        flushScheduled = true
        // Coalesce writes: one HealthKit transaction per ~10 s instead of per message.
        DispatchQueue.main.asyncAfter(deadline: .now() + 10) {
            self.flushScheduled = false
            self.flush()
        }
    }

    func flush() {
        guard !saving, !pending.isEmpty else { return }
        let batch = Array(pending.prefix(500))
        let samples = batch.compactMap(\.sample)
        let maxId = batch.compactMap(\.id).max()
        saving = true

        let finish: (Bool, Error?) -> Void = { ok, error in
            DispatchQueue.main.async {
                self.saving = false
                let locked = (error as? HKError)?.code == .errorDatabaseInaccessible
                if ok || !locked {
                    // Saved — or a permanent error (e.g. permission denied): don't block the queue forever.
                    self.onError?(ok ? nil : "Apple Health: \(error?.localizedDescription ?? "save failed")")
                    self.pending.removeFirst(batch.count)
                    if let maxId { self.onSaved?(maxId) }
                    if ok && !samples.isEmpty { self.onFlushed?() }
                    self.onPendingChanged?(self.pending.count)
                    if !self.pending.isEmpty { self.flush() }
                } else {
                    // iPhone locked: retry when protected data becomes available (or in a minute).
                    DispatchQueue.main.asyncAfter(deadline: .now() + 60) { self.flush() }
                }
            }
        }

        if samples.isEmpty { finish(true, nil) }
        else { store.save(samples) { ok, error in finish(ok, error) } }
    }
}
