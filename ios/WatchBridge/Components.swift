import SwiftUI

extension TimeInterval {
    /// 7h 32m
    var hoursMinutes: String {
        let m = Int(self / 60)
        return m >= 60 ? "\(m / 60)h \(m % 60)m" : "\(m)m"
    }
}

extension SleepStage {
    var color: Color {
        switch self {
        case .awake: .orange
        case .rem: .cyan
        case .core: .blue
        case .deep: .indigo
        case .asleep: .purple
        }
    }
}

struct Card<Content: View>: View {
    let title: String
    let icon: String
    let tint: Color
    @ViewBuilder var content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Label(title, systemImage: icon)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(tint)
            content
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding()
        .background(.background.secondary, in: RoundedRectangle(cornerRadius: 16))
    }
}

struct Stat: View {
    let label: String
    let value: String
    var unit: String = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.caption).foregroundStyle(.secondary)
            HStack(alignment: .firstTextBaseline, spacing: 2) {
                Text(value).font(.title3.weight(.semibold).monospacedDigit())
                if !unit.isEmpty { Text(unit).font(.caption).foregroundStyle(.secondary) }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct DayPicker: View {
    let dashboard: HealthDashboard

    var body: some View {
        HStack {
            Button { dashboard.shiftDay(-1) } label: { Image(systemName: "chevron.left") }
            Spacer()
            Text(dashboard.isToday ? "Today" : dashboard.day.formatted(.dateTime.weekday(.wide).day().month()))
                .font(.headline)
            Spacer()
            Button { dashboard.shiftDay(1) } label: { Image(systemName: "chevron.right") }
                .disabled(dashboard.isToday)
        }
        .padding(.horizontal)
    }
}

struct EmptyChart: View {
    let text: String
    var body: some View {
        Text(text)
            .font(.callout)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, minHeight: 120)
    }
}
