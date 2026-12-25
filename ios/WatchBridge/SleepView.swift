import Charts
import SwiftUI

struct SleepView: View {
    let dashboard: HealthDashboard
    @State private var selected: Date?

    private var night: SleepNight? {
        if let s = selected, let n = dashboard.nights.first(where: { $0.wakeDay == s }) { return n }
        return dashboard.lastNight
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 14) {
                    if let n = night {
                        Card(title: Calendar.current.isDateInToday(n.wakeDay) ? "Last night"
                                    : n.wakeDay.formatted(.dateTime.weekday(.wide).day().month()),
                             icon: "moon.zzz.fill", tint: .indigo) {
                            HStack(alignment: .firstTextBaseline) {
                                Text(n.asleep.hoursMinutes).font(.system(size: 44, weight: .bold, design: .rounded))
                                Text("asleep").foregroundStyle(.secondary)
                            }
                            HStack {
                                Stat(label: "Bedtime", value: n.bedtime.formatted(date: .omitted, time: .shortened))
                                Stat(label: "Woke up", value: n.wake.formatted(date: .omitted, time: .shortened))
                            }
                            HStack {
                                Stat(label: "Time in bed", value: n.inBedSpan.hoursMinutes)
                                Stat(label: "Efficiency", value: "\(Int(n.efficiency * 100))%")
                            }
                            ProgressView(value: min(n.asleep / (dashboard.sleepGoalHours * 3600), 1)) {
                                Text("Goal \(Int(dashboard.sleepGoalHours))h").font(.caption)
                            }
                            .tint(.indigo)
                        }

                        Card(title: "Timeline", icon: "chart.bar.xaxis", tint: .indigo) {
                            Chart(n.segments) { s in
                                BarMark(xStart: .value("Start", s.start), xEnd: .value("End", s.end),
                                        y: .value("Stage", s.stage.rawValue))
                                    .foregroundStyle(s.stage.color)
                                    .cornerRadius(3)
                            }
                            .chartYScale(domain: stageOrder(n))
                            .chartXAxis {
                                AxisMarks(values: .stride(by: .hour, count: 2)) {
                                    AxisGridLine(); AxisValueLabel(format: .dateTime.hour())
                                }
                            }
                            .frame(height: CGFloat(stageOrder(n).count) * 36 + 30)

                            if n.hasStages {
                                ForEach([SleepStage.deep, .core, .rem, .awake]) { st in
                                    let t = n.total(st)
                                    if t > 0 {
                                        HStack {
                                            Circle().fill(st.color).frame(width: 8, height: 8)
                                            Text(st.rawValue)
                                            Spacer()
                                            Text(t.hoursMinutes).monospacedDigit()
                                            Text("\(Int(t / max(n.inBedSpan, 1) * 100))%")
                                                .foregroundStyle(.secondary).frame(width: 40, alignment: .trailing)
                                        }
                                        .font(.callout)
                                    }
                                }
                            } else {
                                Text("Sleep stages (deep/REM) aren't available from this watch – only asleep/awake.")
                                    .font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    } else {
                        Card(title: "Sleep", icon: "moon.zzz.fill", tint: .indigo) {
                            EmptyChart(text: "No sleep recorded yet.\nWear the watch to bed with the bridge running.")
                                .multilineTextAlignment(.center)
                        }
                    }

                    Card(title: "Last 14 nights", icon: "calendar", tint: .indigo) {
                        if dashboard.nights.isEmpty {
                            EmptyChart(text: "No history yet")
                        } else {
                            Chart {
                                ForEach(dashboard.nights) { n in
                                    BarMark(x: .value("Night", n.wakeDay, unit: .day),
                                            y: .value("Hours", n.asleep / 3600))
                                        .foregroundStyle(n.wakeDay == night?.wakeDay ? Color.indigo : Color.indigo.opacity(0.45))
                                        .cornerRadius(4)
                                }
                                if let avg = dashboard.avgSleep {
                                    RuleMark(y: .value("Average", avg / 3600))
                                        .lineStyle(StrokeStyle(lineWidth: 1, dash: [4]))
                                        .foregroundStyle(.secondary)
                                }
                            }
                            .chartXSelection(value: $selected)
                            .chartYAxis { AxisMarks { v in AxisGridLine(); AxisValueLabel { Text("\(v.as(Double.self).map { Int($0) } ?? 0)h") } } }
                            .chartXAxis { AxisMarks(values: .stride(by: .day, count: 2)) { AxisValueLabel(format: .dateTime.day()) } }
                            .frame(height: 170)
                            HStack {
                                Stat(label: "7-night average", value: dashboard.avgSleep?.hoursMinutes ?? "--")
                                Stat(label: "Avg bedtime", value: avgBedtime ?? "--")
                            }
                            Text("Tap a bar to see that night.").font(.caption2).foregroundStyle(.secondary)
                        }
                    }
                }
                .padding()
            }
            .navigationTitle("Sleep")
            .refreshable { await dashboard.reload() }
            .onChange(of: selected) { _, d in
                // Snap a tapped date to the nearest night.
                if let d, !dashboard.nights.contains(where: { $0.wakeDay == d }) {
                    selected = dashboard.nights.min(by: { abs($0.wakeDay.timeIntervalSince(d)) < abs($1.wakeDay.timeIntervalSince(d)) })?.wakeDay
                }
            }
        }
    }

    private func stageOrder(_ n: SleepNight) -> [String] {
        let present = Set(n.segments.map(\.stage))
        return [SleepStage.awake, .rem, .core, .deep, .asleep].filter(present.contains).map(\.rawValue)
    }

    /// Average bedtime over the last 7 nights (minutes measured from noon, so 23:00 and 01:00 average correctly).
    private var avgBedtime: String? {
        let recent = dashboard.nights.suffix(7)
        guard !recent.isEmpty else { return nil }
        let cal = Calendar.current
        let mins = recent.map { n -> Double in
            let c = cal.dateComponents([.hour, .minute], from: n.bedtime)
            return Double(((c.hour! + 12) % 24) * 60 + c.minute!)
        }
        let avg = Int(mins.reduce(0, +) / Double(mins.count))
        let h = (avg / 60 + 12) % 24, m = avg % 60
        let d = cal.date(bySettingHour: h, minute: m, second: 0, of: .now)!
        return d.formatted(date: .omitted, time: .shortened)
    }
}
