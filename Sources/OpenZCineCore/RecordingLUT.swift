import Foundation
import OpenCineMedia
import OpenCineNikon

/// The monitoring look a recording needs to reach Rec.709 when the operator has not picked one
/// (#426). Kotlin twin `RecordingLut` (Android `FeedEffects.kt`), checked against the same vectors.
///
/// Log3G10 (R3D NE) gets Log3G10 to Rec.709, preferring RED's own IPP2 preset once the pack is
/// downloaded; N-Log gets N-Log to Rec.709; SDR and HLG are already display-referred and get no
/// conversion, so they are never graded twice. A body that has not reported its tone reads its
/// codec: R3D is Log3G10, anything else is N-Log, the log every Z body records.
public enum RecordingLUT {
    /// The built-in conversion for a recording, or nil when it is display-referred.
    public static func builtIn(tone: NikonMovieTone?, codec: String?) -> MonitorLUT? {
        switch tone {
        case .log3G10: .log3G10Rec709
        case .nLog: .nLogRec709
        case .sdr, .hlg: nil
        case nil:
            codec.map(PTPCameraPropertyDecoders.isRedLog3G10Codec) == true
                ? .log3G10Rec709 : .nLogRec709
        }
    }

    /// The selection a recording follows: RED's default IPP2 preset stands in for the generated
    /// Log3G10 conversion once the pack is on the phone.
    public static func selection(
        tone: NikonMovieTone?, codec: String?, redLUTs: [StoredCustomLUT]
    ) -> LUTSelection? {
        guard let look = builtIn(tone: tone, codec: codec) else { return nil }
        if look == .log3G10Rec709, let red = LUTLibraryIndex.defaultRedLUT(from: redLUTs) {
            return .stored(category: .red, fileName: red.fileName)
        }
        return .builtIn(look)
    }
}
