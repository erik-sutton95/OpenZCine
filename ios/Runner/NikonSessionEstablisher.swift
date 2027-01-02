import Foundation
import OpenCineCore
import OpenZCineCore

/// One startup attempt. The caller retains ownership of the session until it can publish it or
/// shut it down. The dial and callbacks must not keep the app model alive while the camera answers.
@MainActor
struct NikonSessionEstablisher {
    typealias Dial =
        @MainActor (Bool, NativePairingChallengeHandler?) async throws ->
        NativeCameraSession
    typealias Admission = @MainActor @Sendable () throws -> Void
    typealias Connection = (session: NativeCameraSession, requestedPairing: Bool)

    let host: String
    let requireCurrent: Admission
    let dial: Dial
    let onPairingChallenge: NativePairingChallengeHandler
    let message: (String) -> Void
    let retrying: (any Error) -> Void
    let clock: HostClock

    private var isUSB: Bool { host.hasPrefix(DiscoveredCamera.usbHostKeyPrefix) }

    /// The operator's saved Wi-Fi connection gets one more startup attempt after the AP settles.
    /// A recovery episode owns its own cadence. It must never escalate a saved setup to pairing.
    func connect(strategy: CameraConnectionStrategy, attempt: CameraConnectionTimeout.Attempt)
        async throws -> Connection
    {
        do {
            return try await start(strategy, repairProfile: !attempt.preservesMonitorSurface)
        } catch
            where !isUSB && strategy == .savedProfile && !attempt.preservesMonitorSurface
            && NativeCameraSession.isRetryableEstablishFailure(error, requestPairing: false)
        {
            try requireCurrent()
            retrying(error)
            message("The camera answered slowly. Trying again…")
            try await clock.sleep(.milliseconds(1500))
            return try await start(strategy, repairProfile: true)
        }
    }

    private func start(_ strategy: CameraConnectionStrategy, repairProfile: Bool) async throws
        -> Connection
    {
        try requireCurrent()
        switch strategy {
        case .firstTimePairing:
            return try await pair()
        case .savedProfile:
            do {
                return (try await dial(false, nil), false)
            } catch {
                try requireCurrent()
                // A wedged camera can hang up just like an unknown initiator. Even an operator
                // retry keeps the saved setup until a successful pairing replaces it.
                guard !isUSB, repairProfile, Self.isSavedProfileUnavailable(error) else {
                    throw error
                }
                message("Saved camera profile was out of date. Setting up again…")
                return try await pair()
            }
        case .restoreCameraProfileBeforePairing:
            message("Checking whether this camera already knows your phone…")
            do {
                let session = try await dial(
                    CameraStartupPolicy.startsWithPairingHandshake(for: strategy), nil)
                message("This camera already knows your phone. Restoring the connection…")
                return (session, false)
            } catch {
                try requireCurrent()
                guard !isUSB, Self.isSavedProfileUnavailable(error) else { throw error }
                message("Setting up your camera for the first time…")
                return try await pair()
            }
        }
    }

    private func pair() async throws -> Connection {
        (try await dial(true, onPairingChallenge), true)
    }

    static func isRejectedInitiator(_ error: any Error) -> Bool {
        if case NativeCameraSessionError.initFailed(.rejectedInitiator) = error { return true }
        return false
    }

    private static func isSavedProfileUnavailable(_ error: any Error) -> Bool {
        if case NativeCameraSessionError.savedProfileRequired = error { return true }
        // Some bodies close the socket just after the app-control switch on a new profile.
        if case NativeCameraSessionError.connectionClosed = error { return true }
        return isRejectedInitiator(error)
    }
}
