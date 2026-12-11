import OpenCineCameraVocabulary
import OpenCineCore
import OpenCineNikon
import Testing

@testable import Runner

/// OpenCine #431: the monitor says why the camera will not record (Kotlin
/// `MonitorRecordNoticesTest`).
@MainActor @Suite struct MonitorRecordNoticeTests {
    private let refused = CommandStage.rejected(.cameraRefused)

    @Test func theCamerasReasonDimsRecordWhileItIsNotRecording() {
        // ZR: bit 3 card full, bit 9 still writing.
        let blocks = NativeAppModel.recordBlocks(0x208, cameraName: "ZR")
        #expect(blocks == [.cardFull, .stillWriting])
        #expect(NativeAppModel.recordBlockedReason(blocks) == "Not recording: The card is full.")
        #expect(NativeAppModel.recordBlockedReason([]) == nil)
        #expect(NativeAppModel.recordBlockedReason(nil) == nil)
        #expect(NativeAppModel.recordBlocks(nil, cameraName: "ZR") == nil)
    }

    @Test func onlyALastingReasonIsAnnouncedAndNeverDuringATake() {
        #expect(NativeAppModel.announcedRecordBlock([.cardFull], recording: false) == .cardFull)
        #expect(NativeAppModel.announcedRecordBlock([.cardFull], recording: true) == nil)
        #expect(NativeAppModel.announcedRecordBlock([.stillWriting], recording: false) == nil)
    }

    @Test func aRefusedStartNamesTheCamerasReason() {
        let fallback: (CommandStage, String) -> String? = { _, label in "fallback \(label)" }
        #expect(
            NativeAppModel.recordNote(
                refused, label: "Record", refusal: [.cardWriteProtected], fallback: fallback)
                == "Not recording: The card is write-protected.")
        #expect(
            NativeAppModel.recordNote(refused, label: "Record", refusal: [], fallback: fallback)
                == "fallback Record")
        #expect(
            NativeAppModel.recordNote(
                refused, label: "Stop", refusal: [.cardFull], fallback: fallback)
                == "fallback Stop")
        #expect(
            NativeAppModel.recordNote(
                .outcomeUnknown, label: "Record", refusal: [.cardFull], fallback: fallback)
                == "fallback Record")
    }

    @Test func aTakeTheCardCouldNotKeepUpWithSaysSo() {
        #expect(
            RecordInterruption(nikonErrorCode: 2).notice
                == "Recording stopped: The card is too slow.")
        #expect(
            RecordInterruption(nikonErrorCode: 1).notice
                == "Recording stopped: The camera reported an error.")
    }
}
