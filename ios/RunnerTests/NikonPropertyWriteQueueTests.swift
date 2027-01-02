import Foundation
import OpenZCineCore
import Testing

@testable import Runner

/// SIMULATED safe points backed by a native session and its PTP readback.
@MainActor
struct NikonPropertyWriteQueueTests {
    private func serviceNext(
        _ queue: NikonPropertyWriteQueue, session: NativeCameraSession,
        reported: PTPCameraPropertySnapshot,
        apply: @MainActor (NikonPropertyWrite, NikonPropertyWriteQueue.Outcome) -> Void
    ) async -> Bool {
        await queue.serviceNext(
            session: session, reported: reported, sessionIsCurrent: { true },
            slowWrite: { _, _ in }, apply: { request, outcome, _ in apply(request, outcome) })
    }

    @Test func replacingOnePropertyKeepsTheOtherControlAndConfirmsAfterPublication() async throws {
        let wire = LargeTransferTransport(operations: [.setDevicePropValue, .getDevicePropValue])
        let session = try await open(wire)
        defer { session.close() }
        let queue = NikonPropertyWriteQueue()
        var completed: [String] = []
        var reported = PTPCameraPropertySnapshot()
        queue.enqueue(
            NikonPropertyWrite(
                picker: .stabilization, value: "OFF", write: .electronicVR(on: false),
                completion: { completed.append("old \($0)") }))
        queue.enqueue(
            NikonPropertyWrite(
                picker: .stabilization, value: "SPORT",
                write: try #require(PTPCameraPropertyWrite.vibrationReduction(label: "SPORT")),
                completion: { completed.append("VR \($0)") }))
        queue.enqueue(
            NikonPropertyWrite(
                picker: .stabilization, value: "ON", write: .electronicVR(on: true),
                completion: { completed.append("new \($0) \(reported.electronicVR ?? "?")") }))
        #expect(completed == ["old false"])
        func service() async -> Bool {
            await serviceNext(queue, session: session, reported: reported) { request, outcome in
                guard case .accepted(let result) = outcome, let bytes = result.data else {
                    Issue.record("Missing camera readback")
                    return
                }
                reported = reported.applying(property: request.property, data: bytes)
            }
        }
        #expect(await service())
        #expect(await service())
        #expect(!(await service()))
        let writes = await wire.calls.filter { $0.operation == .setDevicePropValue }
        #expect(
            writes.map(\.parameters) == [
                [PTPPropertyCode.movieVibrationReduction.rawValue],
                [PTPPropertyCode.electronicVR.rawValue],
            ])
        #expect(completed == ["old false", "VR true", "new true ON"])
    }

    @Test func cameraKeepingItsOldValueDoesNotConfirmTheWrite() async throws {
        let wire = LargeTransferTransport(operations: [.setDevicePropValue, .getDevicePropValue])
        let session = try await open(wire)
        defer { session.close() }
        let queue = NikonPropertyWriteQueue()
        var confirmed: [Bool] = []
        let before = PTPCameraPropertySnapshot().applying(property: .electronicVR, data: Data([0]))
        queue.enqueue(
            NikonPropertyWrite(
                picker: .stabilization, value: "ON", write: .electronicVR(on: true),
                completion: { confirmed.append($0) }))
        await wire.refuseNextWrite()
        let serviced = await serviceNext(queue, session: session, reported: before) {
            request, outcome in
            guard case .accepted(let readback) = outcome,
                case .notice = request.feedback(readback, display: before)
            else {
                Issue.record("A silent clamp must reach the operator")
                return
            }
            #expect(readback.data == Data([0]))
        }
        #expect(serviced)
        #expect(confirmed == [false])
    }

    @Test func revokingAWaitingEditPreservesItsFreshSuccessor() async throws {
        let wire = GroupedQueueTransport()
        let session = try await NativeCameraSession.establish(
            transport: wire, host: "usb:SIMULATED", cameraName: "SIMULATED", requestPairing: false)
        defer { session.close() }
        await wire.clearWrites()
        let queue = NikonPropertyWriteQueue()
        let editor = NikonCommandOwner()
        let admission = try #require(queue.admission(for: session, release: editor))
        let before = PTPCameraPropertySnapshot().applying(property: .electronicVR, data: Data([0]))
        var completions: [Bool] = []
        queue.enqueue(
            NikonPropertyWrite(
                picker: .stabilization, value: "OFF", write: .electronicVR(on: false),
                admission: admission, completion: { completions.append($0) }))

        await wire.arm(.read)
        let blocker = Task { try await session.readCameraProperty(.electronicVR) }
        await wire.waitUntilHeld()
        let waiter = Task {
            await serviceNext(queue, session: session, reported: before) { _, outcome in
                guard case .expired = outcome else {
                    Issue.record("The old edit must be refused at the gate")
                    return
                }
                #expect(queue.display(over: before).electronicVR == "ON")
            }
        }
        await wire.waitUntilQueued()
        editor.retire()
        queue.enqueue(
            NikonPropertyWrite(
                picker: .stabilization, value: "ON", write: .electronicVR(on: true),
                admission: queue.admission(for: session), completion: { completions.append($0) }))
        await wire.release()
        _ = try await blocker.value
        #expect(await waiter.value)
        #expect(await wire.writes.isEmpty)
        let sent = await serviceNext(queue, session: session, reported: before) { _, _ in }
        #expect(sent)
        #expect(await wire.writes == [.electronicVR])
        #expect(completions == [false, true])
    }

    @Test func streamRestartDiscardsReadbackFromThePreviousGeneration() async throws {
        let wire = GroupedQueueTransport()
        let session = try await NativeCameraSession.establish(
            transport: wire, host: "usb:SIMULATED", cameraName: "SIMULATED", requestPairing: false)
        defer { session.close() }
        let queue = NikonPropertyWriteQueue()
        var completed: [Bool] = []
        queue.enqueue(
            NikonPropertyWrite(
                picker: .stillSize, value: "DX",
                write: .init(property: .captureAreaCrop, data: Data([StillImageArea.dx.rawValue])),
                admission: queue.admission(for: session), completion: { completed.append($0) }))
        await wire.arm(.read)
        let drain = Task {
            await serviceNext(queue, session: session, reported: .init()) { _, _ in
                Issue.record("A late crop readback must not update the restarted stream")
            }
        }
        await wire.waitUntilHeld()
        queue.retireGeneration()
        await wire.release()
        #expect(await drain.value)
        #expect(completed == [false])
    }

    private func open(_ wire: LargeTransferTransport) async throws -> NativeCameraSession {
        let session = try await NativeCameraSession.establish(
            transport: wire, host: "usb:SIMULATED", cameraName: "SIMULATED", requestPairing: false)
        await wire.clear()
        return session
    }
}
