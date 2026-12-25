import Contacts
import CryptoKit
import Foundation

/// Packs the iPhone's contacts (name + phone numbers) into small chunks for the watch.
enum ContactsSync {
    struct Payload {
        let hash: String
        let count: Int
        let chunks: [Data]
    }

    static var authorized: Bool {
        let s = CNContactStore.authorizationStatus(for: .contacts)
        if #available(iOS 18.0, *), s == .limited { return true }
        return s == .authorized
    }

    static var denied: Bool {
        let s = CNContactStore.authorizationStatus(for: .contacts)
        return s == .denied || s == .restricted
    }

    static func requestAccess() async -> Bool {
        (try? await CNContactStore().requestAccess(for: .contacts)) ?? false
    }

    /// Reads all contacts that have a phone number. Call off the main thread.
    static func build(maxWrite: Int) -> Payload? {
        guard authorized else { return nil }
        let keys: [CNKeyDescriptor] = [
            CNContactFormatter.descriptorForRequiredKeys(for: .fullName),
            CNContactPhoneNumbersKey as CNKeyDescriptor,
            CNContactOrganizationNameKey as CNKeyDescriptor,
        ]
        let request = CNContactFetchRequest(keysToFetch: keys)
        request.sortOrder = .userDefault
        var rows: [[String]] = []
        do {
            try CNContactStore().enumerateContacts(with: request) { c, _ in
                let numbers = c.phoneNumbers.map(\.value.stringValue).filter { !$0.isEmpty }
                guard !numbers.isEmpty else { return }
                let name = CNContactFormatter.string(from: c, style: .fullName)
                    ?? (c.organizationName.isEmpty ? nil : c.organizationName)
                guard let name, !name.isEmpty else { return }
                rows.append([String(name.prefix(60))] + numbers.prefix(5))
            }
        } catch {
            return nil
        }

        let all = (try? JSONSerialization.data(withJSONObject: rows)) ?? Data()
        let hash = SHA256.hash(data: all).prefix(8).map { String(format: "%02x", $0) }.joined()

        // Greedy packing: each write must fit in one BLE packet (the watch doesn't do long writes).
        let budget = max(100, maxWrite - 90)   // room for {"cmd":"contacts","h":…,"i":…,"n":…,"c":[…]}
        var groups: [[[String]]] = [[]]
        var size = 2
        for row in rows {
            let rowSize = (try? JSONSerialization.data(withJSONObject: row).count) ?? 0
            guard rowSize + 1 <= budget else { continue }   // pathological row; skip
            if size + rowSize + 1 > budget, !groups[groups.count - 1].isEmpty {
                groups.append([]); size = 2
            }
            groups[groups.count - 1].append(row)
            size += rowSize + 1
        }
        if rows.isEmpty { groups = [[]] }

        let chunks = groups.enumerated().compactMap { i, g in
            try? JSONSerialization.data(withJSONObject: [
                "cmd": "contacts", "h": hash, "i": i, "n": groups.count, "c": g,
            ] as [String: Any])
        }
        return Payload(hash: hash, count: rows.count, chunks: chunks)
    }
}
