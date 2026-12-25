import Charts
import SwiftUI

struct ActivityView: View {
    let bridge: BridgeManager
    let dashboard: HealthDashboard
    @State private var editingGoal = false

    private var steps: Int { dashboard.isToday ? max(bridge.stepsToday, dashboard.steps) : dashboard.steps }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 14) {
                    DayPicker(dashboard: dashboard)

                    Card(title: "Steps", icon: "figure.walk", tint: .green) {
                        HStack(spacing: 16) {
                            GoalRing(progress: Double(steps) / Double(dashboard.stepGoal)).frame(width: 84, height: 84)
                            VStack(alignment: .leading) {
                                Text(steps.formatted()).font(.system(size: 40, weight: .bold, design: .rounded))
                                Button("Goal: \(dashboard.stepGoal.formatted())") { editingGoal = true }
                                    .font(.caption)
                            }
                        }
                        HStack {
                            Stat(label: "Distance", value: String(format: "%.2f", dashboard.distanceKm), unit: "km")
                            Stat(label: "Active energy", value: "\(dashboard.activeKcal)", unit: "kcal")
                        }
                    }

                    Card(title: "By hour", icon: "chart.bar.fill", tint: .green) {
                        if dashboard.hourlySteps.allSatisfy({ $0.steps == 0 }) {
                            EmptyChart(text: "No steps recorded for this day")
                        } else {
                            Chart(dashboard.hourlySteps) { b in
                                BarMark(x: .value("Hour", b.date, unit: .hour), y: .value("Steps", b.steps))
                                    .foregroundStyle(.green.gradient)
                            }
                            .chartXAxis {
                                AxisMarks(values: .stride(by: .hour, count: 6)) {
                                    AxisGridLine(); AxisValueLabel(format: .dateTime.hour())
                                }
                            }
                            .frame(height: 180)
                            if let peak = dashboard.hourlySteps.max(by: { $0.steps < $1.steps }), peak.steps > 0 {
                                Text("Most active: \(peak.date.formatted(.dateTime.hour())) · \(Int(peak.steps).formatted()) steps")
                                    .font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }

                    Card(title: "Last 7 days", icon: "calendar", tint: .green) {
                        Chart {
                            ForEach(dashboard.weeklySteps) { d in
                                BarMark(x: .value("Day", d.date, unit: .day), y: .value("Steps", d.steps))
                                    .foregroundStyle(d.steps >= Double(dashboard.stepGoal) ? Color.green : Color.green.opacity(0.45))
                                    .cornerRadius(4)
                            }
                            RuleMark(y: .value("Goal", dashboard.stepGoal))
                                .lineStyle(StrokeStyle(lineWidth: 1, dash: [4]))
                                .foregroundStyle(.secondary)
                                .annotation(position: .top, alignment: .leading) {
                                    Text("Goal").font(.caption2).foregroundStyle(.secondary)
                                }
                        }
                        .chartXAxis { AxisMarks(values: .stride(by: .day)) { AxisValueLabel(format: .dateTime.weekday(.narrow)) } }
                        .frame(height: 170)
                        HStack {
                            Stat(label: "Daily average", value: dashboard.avgWeeklySteps.formatted())
                            Stat(label: "Goal reached",
                                 value: "\(dashboard.weeklySteps.filter { $0.steps >= Double(dashboard.stepGoal) }.count)/7 days")
                        }
                    }

                    Text("Includes steps your iPhone counted (Apple Health removes duplicates).")
                        .font(.caption2).foregroundStyle(.secondary)
                }
                .padding()
            }
            .navigationTitle("Activity")
            .refreshable { await dashboard.reload() }
            .sheet(isPresented: $editingGoal) {
                NavigationStack {
                    Form {
                        Stepper("\(dashboard.stepGoal.formatted()) steps", value: Binding(
                            get: { dashboard.stepGoal }, set: { dashboard.stepGoal = $0 }), in: 1000...40000, step: 500)
                    }
                    .navigationTitle("Daily step goal")
                    .toolbar { Button("Done") { editingGoal = false } }
                }
                .presentationDetents([.height(200)])
            }
        }
    }
}
