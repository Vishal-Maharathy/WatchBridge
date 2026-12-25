import SwiftUI

struct ContentView: View {
    let bridge: BridgeManager
    let dashboard: HealthDashboard
    @State private var tab = 0
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        TabView(selection: $tab) {
            SummaryView(bridge: bridge, dashboard: dashboard, tab: $tab)
                .tabItem { Label("Summary", systemImage: "square.grid.2x2.fill") }.tag(0)
            HeartView(bridge: bridge, dashboard: dashboard)
                .tabItem { Label("Heart", systemImage: "heart.fill") }.tag(1)
            ActivityView(bridge: bridge, dashboard: dashboard)
                .tabItem { Label("Activity", systemImage: "figure.walk") }.tag(2)
            SleepView(dashboard: dashboard)
                .tabItem { Label("Sleep", systemImage: "bed.double.fill") }.tag(3)
            DeviceView(bridge: bridge)
                .tabItem { Label("Watch", systemImage: "applewatch.radiowaves.left.and.right") }.tag(4)
        }
        .task {
            await bridge.requestHealthAccess()
            await dashboard.reload()
        }
        .onChange(of: scenePhase, initial: true) { _, phase in
            bridge.setForeground(phase == .active)
            if phase == .active { dashboard.scheduleReload(delay: 0) }
        }
    }
}

struct SummaryView: View {
    let bridge: BridgeManager
    let dashboard: HealthDashboard
    @Binding var tab: Int

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 14) {
                    ConnectionBanner(bridge: bridge)

                    Card(title: "Heart rate", icon: "heart.fill", tint: .red) {
                        HStack(alignment: .firstTextBaseline) {
                            Text(bridge.heartRate.map(String.init) ?? "--")
                                .font(.system(size: 44, weight: .bold, design: .rounded))
                                .contentTransition(.numericText())
                            Text("bpm").foregroundStyle(.secondary)
                            Spacer()
                            if let at = bridge.heartRateAt {
                                Text(at, style: .relative).font(.caption).foregroundStyle(.secondary)
                            }
                        }
                        HStack {
                            Stat(label: "Resting", value: dashboard.hrResting.map(String.init) ?? "--")
                            Stat(label: "Min", value: dashboard.hrMin.map(String.init) ?? "--")
                            Stat(label: "Max", value: dashboard.hrMax.map(String.init) ?? "--")
                        }
                        HeartChart(buckets: dashboard.hrBuckets, day: dashboard.day, compact: true)
                    }
                    .onTapGesture { tab = 1 }

                    Card(title: "Steps", icon: "figure.walk", tint: .green) {
                        HStack(spacing: 16) {
                            GoalRing(progress: Double(max(bridge.stepsToday, dashboard.steps)) / Double(dashboard.stepGoal))
                                .frame(width: 70, height: 70)
                            VStack(alignment: .leading) {
                                Text(max(bridge.stepsToday, dashboard.steps).formatted())
                                    .font(.system(size: 34, weight: .bold, design: .rounded))
                                Text("of \(dashboard.stepGoal.formatted()) goal").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                        HStack {
                            Stat(label: "Distance", value: String(format: "%.2f", dashboard.distanceKm), unit: "km")
                            Stat(label: "Active energy", value: "\(dashboard.activeKcal)", unit: "kcal")
                        }
                    }
                    .onTapGesture { tab = 2 }

                    Card(title: "Sleep", icon: "bed.double.fill", tint: .indigo) {
                        if let n = dashboard.lastNight {
                            HStack(alignment: .firstTextBaseline) {
                                Text(n.asleep.hoursMinutes).font(.system(size: 34, weight: .bold, design: .rounded))
                                Text(Calendar.current.isDateInToday(n.wakeDay) ? "last night" : n.wakeDay.formatted(.dateTime.weekday().day()))
                                    .foregroundStyle(.secondary)
                            }
                            HStack {
                                Stat(label: "Bedtime", value: n.bedtime.formatted(date: .omitted, time: .shortened))
                                Stat(label: "Woke", value: n.wake.formatted(date: .omitted, time: .shortened))
                                Stat(label: "7-day avg", value: dashboard.avgSleep?.hoursMinutes ?? "--")
                            }
                        } else {
                            Text("No sleep recorded yet. Wear the watch to bed.").foregroundStyle(.secondary)
                        }
                    }
                    .onTapGesture { tab = 3 }
                }
                .padding()
            }
            .navigationTitle("WatchBridge")
            .refreshable { await dashboard.reload() }
        }
    }
}

struct ConnectionBanner: View {
    let bridge: BridgeManager
    var body: some View {
        HStack {
            Circle().fill(bridge.link == .connected ? .green : .orange).frame(width: 10, height: 10)
            Text(bridge.link == .connected ? "\(bridge.watchName ?? "Watch") connected" : bridge.link.rawValue)
                .font(.subheadline)
            Spacer()
            if bridge.liveHR && bridge.link == .connected {
                Label("Live", systemImage: "dot.radiowaves.left.and.right").font(.caption).foregroundStyle(.red)
            }
        }
        .padding(.horizontal, 4)
    }
}

struct GoalRing: View {
    let progress: Double
    var body: some View {
        ZStack {
            Circle().stroke(.green.opacity(0.2), lineWidth: 10)
            Circle().trim(from: 0, to: min(progress, 1))
                .stroke(.green, style: StrokeStyle(lineWidth: 10, lineCap: .round))
                .rotationEffect(.degrees(-90))
            Text("\(Int(min(progress, 9.99) * 100))%").font(.caption.bold())
        }
    }
}
