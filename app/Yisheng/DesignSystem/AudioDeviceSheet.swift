import SwiftUI
#if os(iOS)
import AVKit
#endif

/// 选择音频输入和输出设备的面板。
///
/// 输入可以由 App 直接指定。输出在 iOS 上只能交给系统的输出选择器：
/// App 既拿不到完整的输出设备列表，也不能直接指定其中一个。
struct AudioDeviceSheet: View {
    let devices: AudioDevices
    let selectInput: (AudioPort) -> Void

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section {
                    if devices.inputs.isEmpty {
                        Text("没有可用的输入设备")
                            .foregroundStyle(.secondary)
                    } else {
                        ForEach(devices.inputs) { port in
                            Button {
                                selectInput(port)
                            } label: {
                                row(for: port) {
                                    if port.id == devices.currentInputID {
                                        Image(systemName: "checkmark")
                                            .fontWeight(.semibold)
                                            .foregroundStyle(Theme.brand)
                                    }
                                }
                            }
                            .buttonStyle(.plain)
                        }
                    }
                } header: {
                    Text("输入")
                } footer: {
                    Text("默认使用手机自带的麦克风。选用蓝牙耳机的麦克风时，译音会改用通话音质播放。")
                }

                Section {
                    outputRow
                } header: {
                    Text("输出")
                } footer: {
                    Text("输出设备由系统管理：点一下，在系统面板里切换到扬声器、耳机或蓝牙设备。")
                }
            }
            .navigationTitle("音频设备")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") { dismiss() }
                }
            }
            .animation(.smooth(duration: 0.2), value: devices.currentInputID)
        }
        .presentationDetents([.medium, .large])
        .presentationBackground(Color(.systemGroupedBackground))
    }

    private var outputRow: some View {
        row(for: devices.output) {
            HStack(spacing: 4) {
                Text("切换")
                Image(systemName: "chevron.up.chevron.down")
                    .font(.caption.weight(.semibold))
            }
            .foregroundStyle(Theme.brand)
        }
        #if os(iOS)
        // 把系统的输出选择按钮透明地盖在整行上：点这一行就是点它。
        .overlay { SystemRoutePicker() }
        #endif
        .accessibilityAddTraits(.isButton)
    }

    private func row(for port: AudioPort?, @ViewBuilder trailing: () -> some View) -> some View {
        HStack(spacing: 12) {
            Image(systemName: port?.symbol ?? "speaker.wave.2")
                .font(.body.weight(.medium))
                .foregroundStyle(.secondary)
                .frame(width: 28)
            if let port {
                Text(port.name)
                    .font(.body.weight(.medium))
            } else {
                Text("系统默认")
                    .font(.body.weight(.medium))
            }
            Spacer()
            trailing()
        }
        .frame(minHeight: 44)
        .contentShape(Rectangle())
    }
}

#if os(iOS)
/// 系统的音频输出选择器（列出扬声器、耳机、蓝牙设备）。本身不显示图标，只负责接收点击。
private struct SystemRoutePicker: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView {
        let picker = AVRoutePickerView()
        picker.tintColor = .clear
        picker.activeTintColor = .clear
        picker.prioritizesVideoDevices = false
        return picker
    }

    func updateUIView(_ picker: AVRoutePickerView, context: Context) {}
}
#endif
