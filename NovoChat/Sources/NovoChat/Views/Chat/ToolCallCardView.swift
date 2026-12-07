import NovoChatCore
import SwiftUI

struct ToolCallCardView: View {
    let record: ToolCallRecord
    @State private var isExpanded = false

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Button {
                withAnimation(.easeInOut(duration: 0.16)) {
                    isExpanded.toggle()
                }
            } label: {
                HStack(spacing: 8) {
                    statusIcon
                    Image(systemName: record.source == "DuckDuckGo" ? "globe" : "puzzlepiece.extension")
                        .font(.caption)
                        .foregroundStyle(record.source == "DuckDuckGo" ? .blue : .purple)
                    Text(record.displayName)
                        .font(.caption.weight(.semibold))
                    Text(record.source)
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(Color.primary.opacity(0.06), in: Capsule())
                    Spacer()
                    if let ms = record.durationMs {
                        Text("\(ms) ms")
                            .font(.caption2.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }
                    Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 7)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            if isExpanded {
                Divider()
                VStack(alignment: .leading, spacing: 8) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Arguments")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(.secondary)
                        Text(prettyJSON(record.argumentsJSON))
                            .font(.system(.caption, design: .monospaced))
                            .textSelection(.enabled)
                            .padding(8)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(Color.primary.opacity(0.04), in: RoundedRectangle(cornerRadius: 6))
                    }

                    if let output = record.output {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(record.isError ? "Error Output" : "Result")
                                .font(.caption2.weight(.semibold))
                                .foregroundStyle(record.isError ? .red : .secondary)
                            ScrollView {
                                Text(output)
                                    .font(.system(.caption, design: .monospaced))
                                    .textSelection(.enabled)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            .frame(maxHeight: 200)
                            .padding(8)
                            .background(
                                (record.isError ? Color.red.opacity(0.06) : Color.primary.opacity(0.04)),
                                in: RoundedRectangle(cornerRadius: 6)
                            )
                        }
                    }
                }
                .padding(10)
            }
        }
        .background(Color.primary.opacity(0.03), in: RoundedRectangle(cornerRadius: 9, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 9, style: .continuous)
                .strokeBorder(
                    record.isError ? Color.red.opacity(0.35) : Color.primary.opacity(0.1),
                    lineWidth: 1
                )
        )
    }

    @ViewBuilder
    private var statusIcon: some View {
        switch record.status {
        case .pendingApproval:
            Image(systemName: "hand.raised.fill")
                .font(.caption)
                .foregroundStyle(.orange)
        case .running:
            ProgressView()
                .controlSize(.mini)
        case .completed:
            Image(systemName: "checkmark.circle.fill")
                .font(.caption)
                .foregroundStyle(.green)
        case .failed, .rejected:
            Image(systemName: "xmark.circle.fill")
                .font(.caption)
                .foregroundStyle(.red)
        }
    }

    private func prettyJSON(_ raw: String) -> String {
        if let parsed = JSONValue.parse(jsonString: raw) {
            return parsed.prettyPrintedString()
        }
        return raw
    }
}
