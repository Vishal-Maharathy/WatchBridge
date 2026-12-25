import SwiftUI

@main
struct WatchBridgeApp: App {
    // Created at launch (including background relaunches by iOS Bluetooth state restoration).
    @State private var bridge = BridgeManager()
    @State private var dashboard = HealthDashboard()

    var body: some Scene {
        WindowGroup {
            ContentView(bridge: bridge, dashboard: dashboard)
                .onAppear {
                    bridge.onHealthSaved = { [dashboard] in
                        Task { @MainActor in dashboard.scheduleReload() }
                    }
                }
        }
    }
}
