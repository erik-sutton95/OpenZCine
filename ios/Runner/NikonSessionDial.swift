import Foundation
import ImageCaptureCore
import OpenCineCore
import OpenZCineCore
import os

/// The iOS side of a single Nikon dial. All opens of the same USB device share the deadline
/// captured before the previous session was torn down, including a possible ICC recycle.
@MainActor
struct NikonSessionDial {
    let host: String
    let guid: Data
    let usbDeadline: ContinuousClock.Instant
    let retriesInPlace: Bool
    let requireCurrent: NikonSessionEstablisher.Admission
    let diagnostic: (@Sendable (String) -> Void)?
    let wakeProgress: @Sendable (NikonBodyWake.Progress) -> Void
    let stage: (String) -> Void
    let failure: (ConnectionFailure.Reason) -> Void
    let logger: Logger

    func connect(requestPairing: Bool, challenge: NativePairingChallengeHandler?) async throws
        -> NativeCameraSession
    {
        try requireCurrent()
        if host.hasPrefix(DiscoveredCamera.usbHostKeyPrefix) {
            return try await connectUSB(requestPairing: requestPairing, challenge: challenge)
        }
        do {
            return try await connectWiFi(requestPairing: requestPairing, challenge: challenge)
        } catch
            where retriesInPlace && !requestPairing
            && NativeCameraSession.isBusyEstablishFailure(error)
        {
            try requireCurrent()
            // A just-disconnected initiator needs time to relinquish its slot. A rapid retry
            // during that handoff can wedge the camera. A second busy answer goes to the caller.
            logger.info("Body answered busy; retrying once after a handoff settle")
            stage("Camera is in use. Waiting for it to free up…")
            try await Task.sleep(for: .seconds(5))
        } catch
            where retriesInPlace
            && NativeCameraSession.isRetryableEstablishFailure(
                error, requestPairing: requestPairing)
        {
            try requireCurrent()
            // A camera AP can be reachable before PTP-IP is ready. Settle once on this network.
            logger.info(
                "Wi-Fi establish failed once, retrying in place: \(error.localizedDescription, privacy: .private(mask: .hash))"
            )
            try await Task.sleep(for: .seconds(1))
        }
        try requireCurrent()
        return try await connectWiFi(requestPairing: requestPairing, challenge: challenge)
    }

    private func connectWiFi(requestPairing: Bool, challenge: NativePairingChallengeHandler?)
        async throws -> NativeCameraSession
    {
        try await NativeCameraSession.establish(
            host: host, guid: guid, requestPairing: requestPairing,
            onPairingChallenge: challenge, onEstablishmentDiagnostic: diagnostic,
            onWakeProgress: wakeProgress, onLiveViewObject: DemoHarness.captureLiveViewObject)
    }

    private func usbDevice() throws -> ICCameraDevice {
        let browser = USBCameraDeviceBrowser.shared
        if let device = browser.device(forHostKey: host) { return device }
        if browser.isControlAuthorizationDenied {
            failure(.permission(.usb))
            throw NativeCameraSessionError.connectionFailed(
                "USB camera access is off for OpenZCine. Allow it in Settings, then try again."
            )
        }
        failure(.notFound)
        throw NativeCameraSessionError.connectionFailed(
            "The camera isn't plugged in. Connect it to this device with a USB-C cable, then try again."
        )
    }

    private func connectUSB(requestPairing: Bool, challenge: NativePairingChallengeHandler?)
        async throws -> NativeCameraSession
    {
        let device = try usbDevice()
        // ICC can keep enumerating during the probe and even after a recycle.
        stage("Reading the camera's card…")
        let scanTicker = Task { @MainActor in
            while !Task.isCancelled {
                do { try requireCurrent() } catch { return }
                let percent = device.contentCatalogPercentCompleted
                if (1...99).contains(percent) {
                    stage("Reading the camera's card… \(percent)%")
                }
                try? await Task.sleep(for: .milliseconds(700))
            }
        }
        defer { scanTicker.cancel() }

        let transport = try await open(device, recycle: false)
        do {
            try requireCurrent()
            return try await establishUSB(
                transport, device: device, requestPairing: requestPairing, challenge: challenge)
        } catch {
            do { try requireCurrent() } catch {
                transport.close()
                throw error
            }
            // Only a completed native ICC failure can justify recycling a warm session.
            // A PTP refusal, a timeout or cancellation already has its own outcome.
            guard (error as NSError).domain == ICErrorDomain, ContinuousClock.now < usbDeadline
            else { throw error }
            stage("Refreshing the connection…")
            logger.info(
                "USB establish failed once, recycling session: \(error.localizedDescription, privacy: .private(mask: .hash))"
            )
            let retry = try await open(device, recycle: true)
            return try await establishUSB(
                retry, device: device, requestPairing: requestPairing, challenge: challenge)
        }
    }

    private func open(_ device: ICCameraDevice, recycle: Bool) async throws -> USBCameraTransport {
        let transport = USBCameraTransport(device: device)
        do {
            try requireCurrent()
            try await transport.open(until: usbDeadline, recycleFirst: recycle)
            try requireCurrent()
            return transport
        } catch {
            transport.close()
            AppDiagnostics.shared.record(.usbSessionOpen)
            throw error
        }
    }

    private func establishUSB(
        _ transport: USBCameraTransport, device: ICCameraDevice, requestPairing: Bool,
        challenge: NativePairingChallengeHandler?
    ) async throws -> NativeCameraSession {
        try await NativeCameraSession.establish(
            transport: transport, host: host, cameraName: device.name,
            requestPairing: requestPairing,
            onPairingChallenge: challenge, onEstablishmentDiagnostic: diagnostic,
            onLiveViewObject: DemoHarness.captureLiveViewObject)
    }
}
