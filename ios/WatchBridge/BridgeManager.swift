import Contacts
import CoreBluetooth
import Foundation
import Observation

enum WB {
    static let service = CBUUID(string: "7A1E0001-5C3B-4F2A-9B8E-2D6F0C9A1B00")
    static let data    = CBUUID(string: "7A1E0002-5C3B-4F2A-9B8E-2D6F0C9A1B00")
    static let command = CBUUID(string: "7A1E0003-5C3B-4F2A-9B8E-2D6F0C9A1B00")
    static let restoreID = "WatchBridgeCentral"
    static let savedPeripheralKey = "watchPeripheralID"
}

struct SleepSession {
    let start: Date
    let end: Date
    let source: String
    var duration: TimeInterval { end.timeIntervalSince(start) }
}

/// Owns the Bluetooth link to the watch. Runs on the main queue.
@Observable
final class BridgeManager: NSObject {
    enum Link: String {
        case off = "Bluetooth off"
        case unauthorized = "Bluetooth permission denied"
        case searching = "Searching for watch…"
        case connecting = "Connecting…"
        case connected = "Connected"
    }

    var link: Link = .off
    var watchName: String?
    var heartRate: Int?
    var heartRateAt: Date?
    /// Stream 1 Hz heart rate while the app is on screen (never in the background).
    var liveHR = UserDefaults.standard.object(forKey: "liveHR") as? Bool ?? true {
        didSet { UserDefaults.standard.set(liveHR, forKey: "liveHR") }
    }
    var foreground = false
    /// Called after new data lands in Apple Health (dashboard refresh).
    @ObservationIgnored var onHealthSaved: (() -> Void)?
    var stepsToday = 0
    var lastSleep: SleepSession?
    var pendingWrites = 0
    var healthError: String?
    var log: [String] = []

    /// Copy iPhone contacts to the watch (caller names + calling from the watch's Phone app).
    var syncContacts = UserDefaults.standard.object(forKey: "syncContacts") as? Bool ?? true {
        didSet {
            UserDefaults.standard.set(syncContacts, forKey: "syncContacts")
            if syncContacts { syncContactsIfNeeded() }
        }
    }
    var contactsStatus = ""

    @ObservationIgnored private var central: CBCentralManager!
    @ObservationIgnored private var peripheral: CBPeripheral?
    @ObservationIgnored private var commandChar: CBCharacteristic?
    @ObservationIgnored private var buffer = Data()
    @ObservationIgnored private var serviceRetries = 0
    @ObservationIgnored private var writeQueue: [Data] = []
    @ObservationIgnored private var writing = false
    @ObservationIgnored private var watchContactsHash: String?
    @ObservationIgnored private var watchContactsPerm = true
    @ObservationIgnored private var buildingContacts = false
    @ObservationIgnored private let health = HealthWriter()
    @ObservationIgnored private let timeFmt: DateFormatter = {
        let f = DateFormatter(); f.dateFormat = "HH:mm:ss"; return f
    }()

    override init() {
        super.init()
        stepsToday = Self.loadTodaySteps()
        health.onSaved = { [weak self] maxId in
            self?.send(["cmd": "ack", "id": maxId])
        }
        health.onPendingChanged = { [weak self] n in self?.pendingWrites = n }
        health.onError = { [weak self] msg in self?.healthError = msg }
        health.onFlushed = { [weak self] in self?.onHealthSaved?() }
        NotificationCenter.default.addObserver(forName: .stepGoalChanged, object: nil, queue: .main) {
            [weak self] _ in self?.sendGoals()
        }
        NotificationCenter.default.addObserver(forName: .CNContactStoreDidChange, object: nil, queue: .main) {
            [weak self] _ in self?.syncContactsIfNeeded()
        }
        central = CBCentralManager(
            delegate: self, queue: .main,
            options: [CBCentralManagerOptionRestoreIdentifierKey: WB.restoreID]
        )
    }

    func requestHealthAccess() async {
        do { try await health.requestAuthorization() }
        catch { healthError = "Apple Health access: \(error.localizedDescription)" }
    }

    func setLive(_ on: Bool) {
        liveHR = on
        syncLive()
    }

    func setForeground(_ active: Bool) {
        foreground = active
        addLog(active ? "App active" : "App in background")
        syncLive()
        if active {
            reconnect()
            health.flush()
            syncContactsIfNeeded()
        } else if peripheral != nil {
            central.stopScan()   // background: rely on the pending connection, which costs ~nothing
        }
    }

    private func syncLive() {
        addLog("syncLive liveHR=\(liveHR) foreground=\(foreground)")
        send(["cmd": "live", "on": liveHR && foreground])
    }

    func forget() {
        if let p = peripheral { central.cancelPeripheralConnection(p) }
        peripheral = nil
        commandChar = nil
        UserDefaults.standard.removeObject(forKey: WB.savedPeripheralKey)
        watchName = nil
        reconnect()
    }

    // MARK: - Connection management

    private func reconnect() {
        guard central.state == .poweredOn else { return }
        if let p = peripheral, p.state != .disconnected { attach(p); return }
        if let s = UserDefaults.standard.string(forKey: WB.savedPeripheralKey),
           let id = UUID(uuidString: s),
           let p = central.retrievePeripherals(withIdentifiers: [id]).first {
            attach(p)
        } else if let p = central.retrieveConnectedPeripherals(withServices: [WB.service]).first {
            attach(p)
        } else {
            link = .searching
        }
        // A pending connect() reconnects automatically (and relaunches the app in the background)
        // whenever the watch is in range. Scan as well only when we don't know the watch yet, or
        // while the app is open (in case the watch's address changed, e.g. after re-pairing).
        if peripheral?.state != .connected && (peripheral == nil || foreground) {
            central.scanForPeripherals(withServices: [WB.service])
            DispatchQueue.main.asyncAfter(deadline: .now() + 30) { [weak self] in
                guard let self, self.peripheral != nil, !self.foreground || self.link == .connected else { return }
                self.central.stopScan()
            }
        }
    }

    private func attach(_ p: CBPeripheral) {
        peripheral = p
        p.delegate = self
        watchName = p.name ?? watchName
        switch p.state {
        case .connected:
            link = .connected
            p.discoverServices([WB.service])
        default:
            link = .connecting
            central.connect(p)   // no timeout: iOS completes it whenever the watch is in range
        }
    }

    private func send(_ obj: [String: Any]) {
        guard let data = try? JSONSerialization.data(withJSONObject: obj) else { return }
        if obj["cmd"] as? String == "live" { addLog("→ watch \(obj)") }
        enqueueWrite(data)
    }

    /// Writes go out one at a time (each waits for the watch's response).
    private func enqueueWrite(_ data: Data) {
        guard peripheral?.state == .connected, commandChar != nil else { return }
        writeQueue.append(data)
        pumpWrites()
    }

    private func pumpWrites() {
        guard !writing, let p = peripheral, p.state == .connected, let c = commandChar,
              let next = writeQueue.first else { return }
        writing = true
        p.writeValue(next, for: c, type: .withResponse)
    }

    private func sendGoals() {
        send(["cmd": "goals", "steps": UserDefaults.standard.object(forKey: "stepGoal") as? Int ?? 10_000])
    }

    // MARK: - Contacts

    private func syncContactsIfNeeded() {
        guard syncContacts, let p = peripheral, p.state == .connected, commandChar != nil,
              let watchHash = watchContactsHash, !buildingContacts else { return }
        if !ContactsSync.authorized {
            if ContactsSync.denied {
                contactsStatus = "Contacts access denied – enable it in iPhone Settings › Apps › WatchBridge"
            } else if foreground {
                Task { @MainActor in
                    if await ContactsSync.requestAccess() { self.syncContactsIfNeeded() }
                    else { self.contactsStatus = "Contacts access denied" }
                }
            } else {
                contactsStatus = "Open the app to allow contacts access"
            }
            return
        }
        guard watchContactsPerm else {
            contactsStatus = "Allow contacts on the watch (WatchBridge app)"
            return
        }
        buildingContacts = true
        let maxWrite = min(p.maximumWriteValueLength(for: .withoutResponse), 500)
        Task.detached(priority: .utility) {
            let payload = ContactsSync.build(maxWrite: maxWrite)
            await MainActor.run {
                self.buildingContacts = false
                guard let payload else { return }
                if payload.hash == watchHash {
                    self.contactsStatus = "\(payload.count) contacts on watch · up to date"
                    return
                }
                self.contactsStatus = "Sending \(payload.count) contacts…"
                self.addLog("Sending \(payload.count) contacts (\(payload.chunks.count) packets)")
                self.watchContactsHash = payload.hash   // don't resend while the watch applies it
                payload.chunks.forEach(self.enqueueWrite)
            }
        }
    }

    // MARK: - Message handling

    private func receive(_ chunk: Data) {
        buffer.append(chunk)
        if buffer.count > 256 * 1024 { buffer.removeAll() }   // corrupt stream guard
        while let nl = buffer.firstIndex(of: 0x0A) {
            let line = buffer.subdata(in: buffer.startIndex..<nl)
            buffer = buffer.subdata(in: buffer.index(after: nl)..<buffer.endIndex)
            guard let obj = try? JSONSerialization.jsonObject(with: line) as? [String: Any] else { continue }
            handle(obj)
        }
    }

    private func handle(_ m: [String: Any]) {
        let type = m["t"] as? String ?? ""
        switch type {
        case "hr":
            if let v = (m["v"] as? NSNumber)?.intValue, let ts = (m["ts"] as? NSNumber)?.doubleValue {
                let at = Date(timeIntervalSince1970: ts / 1000)
                if heartRateAt == nil || at >= heartRateAt! { heartRate = v; heartRateAt = at }
            }
        case "steps":
            if let today = (m["today"] as? NSNumber)?.intValue,
               let e = (m["e"] as? NSNumber)?.doubleValue,
               Calendar.current.isDateInToday(Date(timeIntervalSince1970: e / 1000)) {
                stepsToday = max(stepsToday, today)
                Self.saveTodaySteps(stepsToday)
            }
        case "hello":
            sendGoals()
            watchContactsHash = m["contacts"] as? String ?? ""
            watchContactsPerm = m["contactsPerm"] as? Bool ?? true
            syncContactsIfNeeded()
            return
        case "today":
            if let n = (m["steps"] as? NSNumber)?.intValue { stepsToday = n; Self.saveTodaySteps(n) }
            return
        case "sleep":
            if let s = (m["s"] as? NSNumber)?.doubleValue, let e = (m["e"] as? NSNumber)?.doubleValue {
                let session = SleepSession(start: Date(timeIntervalSince1970: s / 1000),
                                           end: Date(timeIntervalSince1970: e / 1000),
                                           source: m["by"] as? String ?? "watch")
                if lastSleep == nil || session.end > lastSleep!.end { lastSleep = session }
                addLog("Sleep \(Int(session.duration / 3600))h \(Int(session.duration / 60) % 60)m (\(session.source))")
            }
        default: break
        }
        if type != "hr" || m["live"] == nil { health.ingest(m) } else { health.ingestLive(m) }
    }

    private func addLog(_ s: String) {
        Self.appendToFile(s)
        log.insert("\(timeFmt.string(from: Date()))  \(s)", at: 0)
        if log.count > 30 { log.removeLast() }
    }

    /// Diagnostics log in the app's Documents folder (readable with `devicectl device copy from`).
    static func appendToFile(_ s: String) {
        let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("watchbridge.log")
        // Keep it small: start over once it passes 256 KB.
        if let size = try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? Int, size > 256_000 {
            try? FileManager.default.removeItem(at: url)
        }
        let line = "\(ISO8601DateFormatter().string(from: Date())) \(s)\n"
        if let h = try? FileHandle(forWritingTo: url) {
            h.seekToEndOfFile(); h.write(Data(line.utf8)); try? h.close()
        } else {
            try? Data(line.utf8).write(to: url)
        }
    }

    private static func loadTodaySteps() -> Int {
        let d = UserDefaults.standard
        guard let day = d.object(forKey: "stepsDay") as? Date, Calendar.current.isDateInToday(day) else { return 0 }
        return d.integer(forKey: "stepsToday")
    }

    private static func saveTodaySteps(_ n: Int) {
        UserDefaults.standard.set(Date(), forKey: "stepsDay")
        UserDefaults.standard.set(n, forKey: "stepsToday")
    }
}

// MARK: - CoreBluetooth

extension BridgeManager: CBCentralManagerDelegate, CBPeripheralDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn: reconnect()
        case .unauthorized: link = .unauthorized
        default: link = .off
        }
    }

    func centralManager(_ central: CBCentralManager, willRestoreState dict: [String: Any]) {
        if let p = (dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral])?.first {
            peripheral = p
            p.delegate = self
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover p: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        if let old = peripheral, old.identifier != p.identifier {
            if old.state == .connected { return }
            central.cancelPeripheralConnection(old)
        }
        attach(p)
    }

    func centralManager(_ central: CBCentralManager, didConnect p: CBPeripheral) {
        central.stopScan()
        UserDefaults.standard.set(p.identifier.uuidString, forKey: WB.savedPeripheralKey)
        watchName = p.name ?? watchName
        link = .connected
        addLog("Connected to \(p.name ?? "watch")")
        p.discoverServices([WB.service])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) {
        addLog("Connect failed: \(error?.localizedDescription ?? "unknown")")
        DispatchQueue.main.asyncAfter(deadline: .now() + 2) { self.reconnect() }
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) {
        commandChar = nil
        writeQueue.removeAll()
        writing = false
        watchContactsHash = nil
        buffer.removeAll()
        guard p.identifier == peripheral?.identifier else { return }
        addLog("Disconnected")
        link = .connecting
        central.connect(p)
        if foreground { central.scanForPeripherals(withServices: [WB.service]) }
    }

    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard let svc = p.services?.first(where: { $0.uuid == WB.service }) else {
            // Watch app may be restarting; its service reappears shortly.
            if serviceRetries < 10 {
                serviceRetries += 1
                DispatchQueue.main.asyncAfter(deadline: .now() + 3) { p.discoverServices([WB.service]) }
            }
            return
        }
        serviceRetries = 0
        p.discoverCharacteristics([WB.data, WB.command], for: svc)
    }

    /// The watch app restarted (or was updated) and re-created its GATT service.
    func peripheral(_ p: CBPeripheral, didModifyServices invalidatedServices: [CBService]) {
        guard invalidatedServices.contains(where: { $0.uuid == WB.service }) else { return }
        commandChar = nil
        writeQueue.removeAll()
        writing = false
        buffer.removeAll()
        addLog("Watch app restarted – resubscribing")
        p.discoverServices([WB.service])
    }

    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        for c in service.characteristics ?? [] {
            if c.uuid == WB.data { p.setNotifyValue(true, for: c) }
            if c.uuid == WB.command { commandChar = c }
        }
        syncLive()
    }

    func peripheral(_ p: CBPeripheral, didWriteValueFor c: CBCharacteristic, error: Error?) {
        if !writeQueue.isEmpty { writeQueue.removeFirst() }
        writing = false
        if writeQueue.isEmpty, contactsStatus.hasPrefix("Sending") { contactsStatus = "Saving on watch…" }
        pumpWrites()
    }

    func peripheral(_ p: CBPeripheral, didUpdateValueFor c: CBCharacteristic, error: Error?) {
        guard c.uuid == WB.data, let v = c.value else { return }
        receive(v)
    }
}
