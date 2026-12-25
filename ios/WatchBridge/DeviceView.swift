import SwiftUI

struct DeviceView: View {
    let bridge: BridgeManager

    var body: some View {
        NavigationStack {
            List {
                Section("Watch") {
                    HStack {
                        Circle().fill(bridge.link == .connected ? .green : .orange).frame(width: 10, height: 10)
                        Text(bridge.link.rawValue)
                        Spacer()
                        if let name = bridge.watchName { Text(name).foregroundStyle(.secondary) }
                    }
                    Toggle("Live heart rate while app is open", isOn: Binding(
                        get: { bridge.liveHR }, set: { bridge.setLive($0) }))
                }

                Section {
                    LabeledContent("Waiting to save", value: "\(bridge.pendingWrites)")
                    if let e = bridge.healthError { Text(e).font(.caption).foregroundStyle(.red) }
                } header: { Text("Apple Health") } footer: {
                    Text("In the background the watch sends data in batches about once a minute to save battery. Live mode only runs while this app is on screen.")
                }

                Section {
                    Toggle("Sync contacts to watch", isOn: Binding(
                        get: { bridge.syncContacts }, set: { bridge.syncContacts = $0 }))
                    if !bridge.contactsStatus.isEmpty {
                        Text(bridge.contactsStatus).font(.caption).foregroundStyle(.secondary)
                    }
                } header: { Text("Contacts") } footer: {
                    Text("Names and phone numbers are copied straight to the watch over Bluetooth, so incoming calls show who's calling and you can call contacts from the watch's Phone app (through your iPhone). Updates automatically when your contacts change.")
                }

                Section("Notifications") {
                    Text("iPhone notifications appear on the watch automatically, even when this app is closed. If they stop: **Settings › Bluetooth** › ⓘ next to the watch › turn on **Share System Notifications**.")
                        .font(.callout)
                }

                if !bridge.log.isEmpty {
                    Section("Recent") {
                        ForEach(Array(bridge.log.enumerated()), id: \.offset) { _, line in
                            Text(line).font(.caption.monospaced())
                        }
                    }
                }

                Section {
                    Button("Forget watch", role: .destructive) { bridge.forget() }
                } footer: {
                    Text("Reconnects automatically whenever the watch is in range. Avoid swiping this app away in the app switcher – iOS won't relaunch it in the background after that.")
                }
            }
            .navigationTitle("Watch")
        }
    }
}
