import Foundation
import Observation
import OpenZCineCore

/// The app's Nikon-specific writes. Common controls and record commands stay with
/// NikonMonitorRuntime. A live-view safe point and the idle drain use the same transaction.
@MainActor
@Observable
final class NikonPropertyWriteQueue {
    /// A successful send can still be clamped, ignored or missing its readback. Only matching
    /// bytes can release a dependent command such as the first frame of a Bulb sequence.
    struct Readback {
        let data: Data?
        let confirmed: Bool
        let keptOldValue: Bool

        init(_ data: Data?, write: PTPCameraPropertyWrite, before: PTPCameraPropertySnapshot) {
            self.data = data
            confirmed = data == write.data
            if let data, !confirmed {
                keptOldValue =
                    before.applying(property: write.property, data: data) == before
                    && before.applying(property: write.property, data: write.data) != before
            } else {
                keptOldValue = false
            }
        }
    }

    typealias IsCurrent = @MainActor () -> Bool

    enum Outcome {
        case accepted(Readback)
        case expired(clearTint: Bool)
        case failed(any Error)
    }

    private var pending: [NikonPropertyWrite] = []
    @ObservationIgnored private var drainTask: Task<Void, Never>?
    @ObservationIgnored private(set) var generation = NikonCommandOwner()

    // Optimistic editor targets can outlive removal from the queue while the camera answers.
    var shutterMode: ShutterDisplayMode?
    var shutterUnlock: Bool?
    var baseISOHigh: Bool?
    var isoAuto: Bool?

    var isEmpty: Bool { pending.isEmpty }
    #if DEBUG
        var count: Int { pending.count }
    #endif

    func contains(_ picker: CameraPicker) -> Bool {
        pending.contains { $0.picker == picker }
    }

    /// A stream restart may reuse the same session. Retire its gate waiters as well.
    func retireGeneration() {
        generation.retire()
        generation = NikonCommandOwner()
    }

    func admission(for session: NativeCameraSession, release: NikonCommandOwner? = nil)
        -> NikonCommandAdmission?
    {
        guard let owner = session.commandOwner else { return nil }
        return NikonCommandAdmission(owner: owner) { [generation] in
            generation.isActive && release?.isActive != false
        }
    }

    /// Coalesce by concrete PTP property. A Kelvin edit still sends both mode and temperature.
    func enqueue(_ request: NikonPropertyWrite) {
        discard { $0.property == request.property }
        pending.append(request)
    }

    func cancelInterval(_ owner: NikonCommandOwner) {
        discard { $0.intervalOwner === owner }
    }

    func reset() {
        discard { _ in true }
        shutterMode = nil
        shutterUnlock = nil
        baseISOHigh = nil
        isoAuto = nil
    }

    /// Detach the requests before calling their completions. A completion may enqueue more work.
    @discardableResult
    private func discard(where matches: (NikonPropertyWrite) -> Bool) -> [NikonPropertyWrite] {
        var dropped: [NikonPropertyWrite] = []
        pending.removeAll { request in
            guard matches(request) else { return false }
            dropped.append(request)
            return true
        }
        for request in dropped { request.completion?(false) }
        return dropped
    }

    /// Rebuild the display from camera observations and only the edits that survived revocation.
    func display(over reported: PTPCameraPropertySnapshot) -> PTPCameraPropertySnapshot {
        pending.reduce(reported) { $0.applying(property: $1.property, data: $1.write.data) }
    }

    /// Protect a pending shutter circuit, control lock or ISO base from stale round-robin reads.
    func suppressesPoll(_ property: PTPPropertyCode, display: PTPCameraPropertySnapshot) -> Bool {
        switch property {
        case .movieShutterMode:
            if let shutterMode, display.shutterMode != shutterMode { return true }
        case .movieTVLockSetting:
            if let shutterUnlock, display.shutterLocked != !shutterUnlock { return true }
        case .movieBaseISO:
            if baseISOHigh != nil { return true }
        default:
            return false
        }
        return pending.contains { $0.property == property }
    }

    /// Returns the shutter mode whose dependent options must be refreshed, if any. The tab
    /// stays optimistic through a lagging readback and can settle in a later property poll.
    func reconcile(_ write: PTPCameraPropertyWrite, display: PTPCameraPropertySnapshot)
        -> ShutterDisplayMode?
    {
        guard write.property == .movieShutterMode else {
            clearTarget(write.property)
            return nil
        }
        let requested = shutterMode ?? PTPCameraPropertyDecoders.shutterMode(write.data[0])
        guard display.shutterMode == requested else { return nil }
        shutterMode = nil
        return requested
    }

    /// A poll can confirm a shutter change that was still settling on the immediate readback.
    func reconcilePoll(_ property: PTPPropertyCode, display: PTPCameraPropertySnapshot)
        -> ShutterDisplayMode?
    {
        if property == .movieShutterMode, let mode = shutterMode, display.shutterMode == mode {
            shutterMode = nil
            return mode
        }
        if property == .movieTVLockSetting, let unlock = shutterUnlock,
            display.shutterLocked == !unlock
        {
            shutterUnlock = nil
        }
        return nil
    }

    private func clearTarget(_ property: PTPPropertyCode) {
        switch property {
        case .movieShutterMode: shutterMode = nil
        case .movieTVLockSetting: shutterUnlock = nil
        case .movieBaseISO: baseISOHigh = nil
        case .movieISOAutoControl, .stillISOAutoControl: isoAuto = nil
        default: break
        }
    }

    /// An expired receipt was refused before its first send. A fresh request for the same
    /// property still owns its target, even when it arrived while the old request was waiting.
    private func expire(_ request: NikonPropertyWrite, owner: NikonCommandOwner?) -> Outcome {
        let others = discard { $0.admission?.admits(owner) == false }
        var clearTint = false
        for refused in [request] + others {
            guard !pending.contains(where: { $0.property == refused.property }) else { continue }
            clearTarget(refused.property)
            if refused.picker == .whiteBalance { clearTint = true }
        }
        return .expired(clearTint: clearTint)
    }

    /// Rapid taps extend one drain when the monitor is down. Gyro restoration can also need
    /// the drain during teardown while the monitor is still up.
    func drainIfIdle(
        monitorPresented: Bool, service: @escaping @MainActor () async -> Bool
    ) {
        guard !monitorPresented || pending.contains(where: { $0.gyroRestore != nil }),
            drainTask == nil
        else { return }
        drainTask = Task { [weak self] in
            // A cancelled drain may return after its successor has started.
            defer { if !Task.isCancelled { self?.drainTask = nil } }
            while !Task.isCancelled {
                guard await service() else { return }
            }
        }
    }

    func cancelDrain() {
        drainTask?.cancel()
        drainTask = nil
    }

    /// Services at most one write. Once the native gate accepts a send, the camera's readback
    /// remains authoritative even if the submitting editor subsequently loses control.
    func serviceNext(
        session: NativeCameraSession, reported: PTPCameraPropertySnapshot,
        sessionIsCurrent: @escaping IsCurrent,
        slowWrite: @MainActor (PTPPropertyCode, Double) -> Void,
        apply: @MainActor (NikonPropertyWrite, Outcome, _ isCurrent: IsCurrent) async -> Void
    ) async -> Bool {
        guard !pending.isEmpty, sessionIsCurrent() else { return false }
        let owner = generation
        func isCurrent() -> Bool { owner.isActive && sessionIsCurrent() }

        let request = pending.removeFirst()
        var confirmed = false
        defer { request.completion?(confirmed) }
        do {
            let start = ContinuousClock.now
            if let admission = request.admission {
                try await session.writeCameraProperty(request.write, admission: admission)
            } else {
                try await session.writeCameraProperty(request.write)
            }
            guard isCurrent() else { return true }
            let seconds = start.duration(to: .now) / .seconds(1)
            if seconds > 1.5 { slowWrite(request.property, seconds) }
            let data = try? await session.readCameraProperty(request.property)
            guard isCurrent() else { return true }
            let readback = Readback(data, write: request.write, before: reported)
            await apply(request, .accepted(readback), isCurrent)
            // The interval callback needs the newly published reported shutter speed.
            confirmed = isCurrent() && readback.confirmed
        } catch {
            guard isCurrent() else { return true }
            if case NativeCameraSessionError.commandAuthorityExpired = error {
                await apply(request, expire(request, owner: session.commandOwner), isCurrent)
            } else {
                clearTarget(request.property)
                await apply(request, .failed(error), isCurrent)
            }
        }
        return true
    }
}
