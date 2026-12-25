import Charts
import SwiftUI

struct HeartChart: View {
    let buckets: [HRBucket]
    let day: Date
    var compact = false

    var body: some View {
        if buckets.isEmpty {
            EmptyChart(text: "No heart rate data for this day")
        } else {
            Chart(buckets) { b in
                AreaMark(x: .value("Time", b.start), yStart: .value("Min", b.min), yEnd: .value("Max", b.max))
                    .foregroundStyle(.red.opacity(0.18))
                LineMark(x: .value("Time", b.start), y: .value("BPM", b.avg))
                    .foregroundStyle(.red)
                    .interpolationMethod(.catmullRom)
            }
            .chartXScale(domain: day...Calendar.current.date(byAdding: .day, value: 1, to: day)!)
            .chartXAxis {
                AxisMarks(values: .stride(by: .hour, count: 6)) {
                    AxisGridLine(); AxisValueLabel(format: .dateTime.hour())
                }
            }
            .chartYScale(domain: .automatic(includesZero: false))
            .frame(height: compact ? 90 : 220)
        }
    }
}

struct HeartView: View {
    let bridge: BridgeManager
    let dashboard: HealthDashboard

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 14) {
                    DayPicker(dashboard: dashboard)

                    if dashboard.isToday {
                        Card(title: "Now", icon: "waveform.path.ecg", tint: .red) {
                            HStack(alignment: .firstTextBaseline) {
                                Text(bridge.heartRate.map(String.init) ?? "--")
                                    .font(.system(size: 56, weight: .bold, design: .rounded))
                                    .contentTransition(.numericText())
                                Text("bpm").foregroundStyle(.secondary)
                                Spacer()
                                if let at = bridge.heartRateAt {
                                    Text(at, style: .relative).font(.caption).foregroundStyle(.secondary)
                                }
                            }
                            Text(bridge.liveHR ? "Live while this app is open" : "Updates every minute")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                    }

                    Card(title: "Day", icon: "heart.fill", tint: .red) {
                        HStack {
                            Stat(label: dashboard.hrRestingEstimated ? "Resting (est.)" : "Resting",
                                 value: dashboard.hrResting.map(String.init) ?? "--", unit: "bpm")
                            Stat(label: "Average", value: dashboard.hrAvg.map(String.init) ?? "--", unit: "bpm")
                        }
                        HStack {
                            Stat(label: "Lowest", value: dashboard.hrMin.map(String.init) ?? "--", unit: "bpm")
                            Stat(label: "Highest", value: dashboard.hrMax.map(String.init) ?? "--", unit: "bpm")
                        }
                        HeartChart(buckets: dashboard.hrBuckets, day: dashboard.day)
                        Text("Line: 10-minute average · band: lowest–highest · \(dashboard.hrSamples) readings")
                            .font(.caption2).foregroundStyle(.secondary)
                    }

                    Card(title: "Last 7 days", icon: "calendar", tint: .red) {
                        if dashboard.hrWeek.isEmpty {
                            EmptyChart(text: "Not enough data yet")
                        } else {
                            Chart(dashboard.hrWeek) { d in
                                BarMark(x: .value("Day", d.start, unit: .day),
                                        yStart: .value("Min", d.min), yEnd: .value("Max", d.max), width: 14)
                                    .foregroundStyle(.red.opacity(0.35))
                                    .clipShape(Capsule())
                                PointMark(x: .value("Day", d.start, unit: .day), y: .value("Avg", d.avg))
                                    .foregroundStyle(.red)
                            }
                            .chartXAxis { AxisMarks(values: .stride(by: .day)) { AxisValueLabel(format: .dateTime.weekday(.narrow)) } }
                            .chartYScale(domain: .automatic(includesZero: false))
                            .frame(height: 160)
                            Text("Bar: daily range · dot: daily average").font(.caption2).foregroundStyle(.secondary)
                        }
                    }
                }
                .padding()
            }
            .navigationTitle("Heart")
            .refreshable { await dashboard.reload() }
        }
    }
}
