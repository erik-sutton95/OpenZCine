import Foundation
import OpenCineCore
import OpenZCineCore
import Testing

@testable import Runner

/// SIMULATED startup traces through the same profile decision used by the phone.
@MainActor
struct NikonSessionEstablisherTests {
    @Test func onlyAnOperatorCanRepairASavedWiFiProfile() async throws {
        for attempt in [
            CameraConnectionTimeout.Attempt.newConnection, .preFrameReconnect, .sessionRecovery,
        ] {
            let camera = try await establishedSession()
            defer { camera.close() }
            var requests: [Bool] = []
            let startup = NikonSessionEstablisher(
                host: "192.0.2.10", requireCurrent: {},
                dial: { pairing, challenge in
                    requests.append(pairing)
                    #expect((challenge != nil) == pairing)
                    guard pairing else { throw NativeCameraSessionError.connectionClosed }
                    return camera
                },
                onPairingChallenge: { _ in true }, message: { _ in },
                retrying: { _ in Issue.record("Unexpected second startup") }, clock: .live)
            do {
                let connection = try await startup.connect(
                    strategy: .savedProfile, attempt: attempt)
                #expect(attempt == .newConnection)
                #expect(connection.session === camera && connection.requestedPairing)
                #expect(requests == [false, true])
            } catch NativeCameraSessionError.connectionClosed {
                #expect(attempt != .newConnection)
                #expect(requests == [false])
            }
        }
    }

    @Test func unknownUSBDeviceProbesOnceWithoutNetworkPairing() async throws {
        var requests: [Bool] = []
        let startup = NikonSessionEstablisher(
            host: "usb:SIMULATED", requireCurrent: {},
            dial: { pairing, _ in
                requests.append(pairing)
                throw NativeCameraSessionError.savedProfileRequired
            },
            onPairingChallenge: { _ in true }, message: { _ in },
            retrying: { _ in Issue.record("Unexpected USB retry") }, clock: .live)
        do {
            _ = try await startup.connect(
                strategy: .restoreCameraProfileBeforePairing, attempt: .newConnection)
            Issue.record("A failed USB probe must surface the failure")
        } catch NativeCameraSessionError.savedProfileRequired {
            #expect(requests == [false])
        }
    }

    @Test func onlyAnExplicitSavedWiFiConnectionRetriesATimeout() async throws {
        let cases: [(String, CameraConnectionTimeout.Attempt, [Bool])] = [
            ("192.0.2.12", .newConnection, [false, false]),
            ("192.0.2.12", .preFrameReconnect, [false]),
            ("192.0.2.12", .sessionRecovery, [false]),
            ("usb:SIMULATED", .newConnection, [false]),
        ]
        var clock = HostClock.live
        clock.sleep = { _ in }
        for (host, attempt, expected) in cases {
            var requests: [Bool] = []
            let startup = NikonSessionEstablisher(
                host: host, requireCurrent: {},
                dial: { pairing, _ in
                    requests.append(pairing)
                    guard requests.count <= 2 else { throw CancellationError() }
                    throw NativeCameraSessionError.timeout("SIMULATED")
                },
                onPairingChallenge: { _ in true }, message: { _ in }, retrying: { _ in },
                clock: clock)
            do {
                _ = try await startup.connect(strategy: .savedProfile, attempt: attempt)
                Issue.record("Persistent timeout must reach the caller")
            } catch NativeCameraSessionError.timeout {
                #expect(requests == expected)
            }
        }
    }

    @Test func replacementDuringTheSavedProfileRetryCannotDialAgain() async throws {
        var clock = HostClock.live
        let owner = NikonCommandOwner()
        clock.sleep = { _ in owner.retire() }
        var requests: [Bool] = []
        let startup = NikonSessionEstablisher(
            host: "192.0.2.11",
            requireCurrent: { guard owner.isActive else { throw CancellationError() } },
            dial: { pairing, _ in
                requests.append(pairing)
                throw NativeCameraSessionError.timeout("SIMULATED")
            },
            onPairingChallenge: { _ in true }, message: { _ in }, retrying: { _ in },
            clock: clock)
        await #expect(throws: CancellationError.self) {
            _ = try await startup.connect(strategy: .savedProfile, attempt: .newConnection)
        }
        #expect(requests == [false])
    }

    private func establishedSession() async throws -> NativeCameraSession {
        try await NativeCameraSession.establish(
            transport: LargeTransferTransport(operations: [.getDevicePropValue]),
            host: "usb:SIMULATED", cameraName: "SIMULATED", requestPairing: false)
    }
}
