import SwiftUI
import AVFoundation

/// Where this iPhone/iPad's sound is going right now, kept up to date as headphones come and go: the iOS version
/// of Android's sound check (iOS shows less than Android, but it does tell apps the output). Any headphones count:
/// wired (jack or adapter), USB-C, Bluetooth, AirPods.
@MainActor
final class SoundRoute: ObservableObject {
    static let shared = SoundRoute()
    @Published private(set) var outputName = ""
    @Published private(set) var toHeadphones = false
    @Published private(set) var volume: Float = 1

    private var observers: [NSObjectProtocol] = []
    private var volumeWatch: NSKeyValueObservation?

    private init() {
        update()
        observers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.update() }
        })
        volumeWatch = AVAudioSession.sharedInstance().observe(\.outputVolume, options: [.new]) { [weak self] s, _ in
            let v = s.outputVolume
            Task { @MainActor in self?.volume = v }
        }
    }

    static let headphoneTypes: Set<AVAudioSession.Port> = [.headphones, .bluetoothA2DP, .bluetoothLE, .bluetoothHFP, .usbAudio, .lineOut]

    private func update() {
        let s = AVAudioSession.sharedInstance()
        let out = s.currentRoute.outputs.first
        outputName = out?.portName ?? ""
        toHeadphones = out.map { Self.headphoneTypes.contains($0.portType) } ?? false
        volume = s.outputVolume
    }
}

/// A short line under the headphone controls: sound in the headphones (✓), or what's wrong and a one-tap fix
/// (choose the headphones in Apple's own output picker).
struct SoundRouteBanner: View {
    @ObservedObject private var route = SoundRoute.shared

    var body: some View {
        HStack(spacing: 10) {
            if route.toHeadphones && route.volume > 0 {
                Label("Sound is going to \(route.outputName)", systemImage: "checkmark.circle.fill")
                    .font(.footnote.weight(.semibold)).foregroundStyle(.green)
            } else if route.toHeadphones {
                Label("Your volume is all the way down", systemImage: "speaker.slash.fill")
                    .font(.footnote.weight(.semibold)).foregroundStyle(Q.primary)
            } else {
                Label("Sound is on \(route.outputName.isEmpty ? "this device" : route.outputName), not headphones. Plug in or connect them, or pick them here:", systemImage: "exclamationmark.triangle.fill")
                    .font(.footnote.weight(.semibold)).foregroundStyle(Q.primary)
            }
            Spacer(minLength: 0)
            if !route.toHeadphones { RoutePicker().frame(width: 44, height: 44) }
        }
    }
}
