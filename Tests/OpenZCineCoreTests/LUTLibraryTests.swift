import Foundation
import Testing

@testable import OpenZCineCore

@Test func defaultRedLUTPrefersRec709MediumContrastThenFallsBack() {
    let set = [
        StoredCustomLUT(fileName: "RED_FilmBias_N-Log_to_Rec709.cube"),
        StoredCustomLUT(fileName: "N-Log_REC709_HIGH_CONTRAST.cube"),
        StoredCustomLUT(fileName: "N-Log_REC709_MEDIUM_CONTRAST.cube"),
    ]
    #expect(
        LUTLibraryIndex.defaultRedLUT(from: set)?.fileName == "N-Log_REC709_MEDIUM_CONTRAST.cube")
    #expect(
        LUTLibraryIndex.defaultRedLUT(from: [StoredCustomLUT(fileName: "A.cube")])?.fileName
            == "A.cube")
    #expect(LUTLibraryIndex.defaultRedLUT(from: []) == nil)
}

@Test func defaultRedLUTPrefersMediumContrastSoftRolloffRec709() {
    let set = [
        StoredCustomLUT(
            fileName:
                "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_1_Hard size_33 v1.13.cube"),
        StoredCustomLUT(
            fileName:
                "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_4_VerySoft size_33 v1.13.cube"
        ),
        StoredCustomLUT(
            fileName:
                "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_3_Soft size_33 v1.13.cube"),
        StoredCustomLUT(
            fileName:
                "RWG_Log3G10 to REC2020_BT1886 with MEDIUM_CONTRAST and R_3_Soft size_33 v1.13.cube"
        ),
    ]
    #expect(
        LUTLibraryIndex.defaultRedLUT(from: set)?.fileName
            == "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_3_Soft size_33 v1.13.cube")
}

/// #426: RED's default output transform is Rec.709 BT.1886, medium contrast, medium roll-off.
/// Shared vectors with Android `NikonAssistInspectorTest` (`defaultRedLutEntry`).
@Test func defaultRedLUTPrefersREDsDefaultMediumRollOff() {
    let hard = "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_1_Hard size_33 v1.13.cube"
    let medium =
        "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_2_Medium size_33 v1.13.cube"
    let soft = "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_3_Soft size_33 v1.13.cube"
    let verySoft =
        "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_4_VerySoft size_33 v1.13.cube"
    let highMedium =
        "RWG_Log3G10 to REC709_BT1886 with HIGH_CONTRAST and R_2_Medium size_33 v1.13.cube"
    let rec2020Medium =
        "RWG_Log3G10 to REC2020_BT1886 with MEDIUM_CONTRAST and R_2_Medium size_33 v1.13.cube"
    func pick(_ names: [String]) -> String? {
        LUTLibraryIndex.defaultRedLUT(from: names.map { StoredCustomLUT(fileName: $0) })?.fileName
    }
    #expect(pick([rec2020Medium, highMedium, verySoft, soft, hard, medium]) == medium)
    #expect(pick([rec2020Medium, highMedium, verySoft, hard, soft]) == soft)
    #expect(pick([rec2020Medium, highMedium, verySoft, hard]) == verySoft)
    #expect(pick([rec2020Medium, highMedium]) == highMedium)
    #expect(pick([rec2020Medium]) == rec2020Medium)
}

/// #426: the default look follows the recording. Shared vectors with Android `RecordingLutTest`.
@Test func recordingLUTFollowsTheToneThenTheCodec() {
    #expect(RecordingLUT.builtIn(tone: .log3G10, codec: "H.265") == .log3G10Rec709)
    #expect(RecordingLUT.builtIn(tone: .nLog, codec: "R3D NE") == .nLogRec709)
    #expect(RecordingLUT.builtIn(tone: .sdr, codec: "H.265") == nil)
    #expect(RecordingLUT.builtIn(tone: .hlg, codec: "ProRes 422 HQ") == nil)
    #expect(RecordingLUT.builtIn(tone: nil, codec: "R3D NE") == .log3G10Rec709)
    #expect(RecordingLUT.builtIn(tone: nil, codec: "N-RAW") == .nLogRec709)
    #expect(RecordingLUT.builtIn(tone: nil, codec: nil) == .nLogRec709)
    let red = StoredCustomLUT(
        fileName:
            "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_2_Medium size_33 v1.13.cube")
    #expect(
        RecordingLUT.selection(tone: .log3G10, codec: nil, redLUTs: [red])
            == .stored(category: .red, fileName: red.fileName))
    #expect(
        RecordingLUT.selection(tone: .log3G10, codec: nil, redLUTs: []) == .builtIn(.log3G10Rec709))
    // RED's presets read Log3G10 only: an N-Log recording keeps the N-Log conversion.
    #expect(
        RecordingLUT.selection(tone: .nLog, codec: nil, redLUTs: [red]) == .builtIn(.nLogRec709))
    #expect(RecordingLUT.selection(tone: .sdr, codec: nil, redLUTs: [red]) == nil)
}

/// #426: a fresh install and the old untouched default follow the recording; any pick is kept.
@Test func assistConfigurationFollowsTheRecordingUntilTheOperatorPicks() throws {
    var fresh = AssistConfiguration()
    #expect(fresh.lutFollowsRecording)
    #expect(fresh.effectiveLUT(tone: .nLog, codec: nil, redLUTs: []) == .builtIn(.nLogRec709))
    #expect(fresh.effectiveLUT(tone: .sdr, codec: nil, redLUTs: []) == nil)
    fresh.selectedLUT = .builtIn(.monochrome)
    #expect(!fresh.lutFollowsRecording)
    #expect(fresh.effectiveLUT(tone: .sdr, codec: nil, redLUTs: []) == .builtIn(.monochrome))
    fresh.lutFollowsRecording = true
    #expect(fresh.effectiveLUT(tone: .log3G10, codec: nil, redLUTs: []) == .builtIn(.log3G10Rec709))
    let round = try JSONDecoder().decode(
        AssistConfiguration.self, from: JSONEncoder().encode(fresh))
    #expect(round.lutFollowsRecording && round.selectedLUT == .builtIn(.monochrome))

    // Blobs from before the flag: the old untouched default follows; a real pick stays put.
    func legacy(_ selection: LUTSelection) throws -> AssistConfiguration {
        var object =
            try JSONSerialization.jsonObject(
                with: JSONEncoder().encode(AssistConfiguration(selectedLUT: selection)))
            as! [String: Any]
        object["lutFollowsRecording"] = nil
        return try JSONDecoder().decode(
            AssistConfiguration.self, from: JSONSerialization.data(withJSONObject: object))
    }
    #expect(try legacy(.builtIn(.log3G10Rec709)).lutFollowsRecording)
    #expect(try !legacy(.builtIn(.nLogRec709)).lutFollowsRecording)
    #expect(try !legacy(.stored(category: .custom, fileName: "Show.cube")).lutFollowsRecording)
}

@Test func redPresetNameDropsSourceContrastWordsSizeAndVersion() {
    // Real RED IPP2 names: ".../<output>_BT1886 with <contrast>_CONTRAST and R_<n>_<rolloff>
    // size_33 v1.13.cube". Keep output · contrast · rolloff; drop the shared source, "_CONTRAST",
    // the R_n index, and the size/version metadata.
    #expect(
        RedPresetName.short(
            "RWG_Log3G10 to REC2020_BT1886 with HIGH_CONTRAST and R_1_Hard size_33 v1.13.cube")
            == "Rec.2020 · High · Hard")
    #expect(
        RedPresetName.short(
            "RWG_Log3G10 to REC709_BT1886 with NO_CONTRAST and R_3_Soft size_33 v1.13.cube")
            == "Rec.709 · No · Soft")
}

@Test func redPresetNameSplitsCamelCasedRolloff() {
    #expect(
        RedPresetName.short(
            "RWG_Log3G10 to REC709_BT1886 with MEDIUM_CONTRAST and R_4_VerySoft size_33 v1.13.cube")
            == "Rec.709 · Medium · Very soft")
}

@Test func redPresetNameFallsBackForUnpatternedNames() {
    #expect(RedPresetName.short("My Custom Look.cube") == "My Custom Look")
}
