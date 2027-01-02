/// The wire lifetime of one interval frame. Only successful initiation starts the hold clock.
/// A stop during initiation needs a close if the camera accepts the release.
public struct IntervalExposure: Sendable {
    // The raw values and order are the JNI wire. The Android controller takes one copy of
    // this small table and drives it alongside its suspending camera operations.
    private enum Phase: UInt8, CaseIterable {
        case preparing, queued, initiating, exposing, closing, cancelled, stopping, due

        func next(_ signal: Signal) -> Phase {
            switch (self, signal) {
            case (.preparing, .confirmed): .queued
            case (.queued, .begin): .initiating
            case (.initiating, .accepted): .exposing
            case (.preparing, .stop), (.queued, .stop): .cancelled
            case (.initiating, .stop): .stopping
            case (.stopping, .accepted), (.exposing, .stop): .due
            case (.exposing, .close), (.due, .close): .closing
            default: self
            }
        }
    }

    private enum Signal: CaseIterable {
        case confirmed, begin, accepted, stop, close
    }

    /// The next phase for each (phase, signal) pair in row-major order.
    public static let transitions: [UInt8] = Phase.allCases.flatMap { phase in
        Signal.allCases.map { phase.next($0).rawValue }
    }

    private var phase: Phase
    private let openSeconds: Double?
    /// Monotonic time at which the camera accepted the release.
    public private(set) var startedAt: Double?

    /// Ordinary releases need no shutter change. Timed releases require fresh confirmation.
    public init(openSeconds: Double?) {
        self.openSeconds = openSeconds
        phase = openSeconds == nil ? .queued : .preparing
    }

    /// Whether Stop discarded this frame before initiation.
    public var cancelled: Bool { phase == .cancelled }

    /// Accept a matching camera readback for this frame.
    public mutating func shutterConfirmed() {
        phase = phase.next(.confirmed)
    }

    /// Claims the release once, before entering the camera's transaction gate.
    public mutating func beginRelease() -> Bool {
        let next = phase.next(.begin)
        guard next != phase else { return false }
        phase = next
        return true
    }

    /// Marks an accepted initiation, including one that crossed a Stop request.
    public mutating func initiated(at now: Double) {
        let next = phase.next(.accepted)
        guard next != phase else { return }
        startedAt = now
        phase = next
    }

    /// Cancel unsent work. An accepted open exposure still needs its close.
    public mutating func stop() {
        phase = phase.next(.stop)
    }

    /// Next close time, or nil while unsent, already closing or using the body's shutter.
    public var closeDeadline: Double? {
        guard let startedAt, let openSeconds else { return nil }
        switch phase {
        case .due: return startedAt
        case .exposing: return startedAt + openSeconds
        default: return nil
        }
    }

    /// Claims the termination at most once and only after initiation.
    public mutating func requestClose(at now: Double) -> Bool {
        guard let closeDeadline, now >= closeDeadline else { return false }
        phase = phase.next(.close)
        return true
    }
}
