import Foundation
import OpenZCineCore

import enum OpenCineCameraVocabulary.ControlRefusal

/// One editor's request, including the authority captured at submission and its feedback.
struct NikonPropertyWrite {
    let picker: CameraPicker
    let value: String
    let write: PTPCameraPropertyWrite
    let admission: NikonCommandAdmission?
    let completion: ((Bool) -> Void)?
    let gyroRestore: Bool?
    let intervalOwner: NikonCommandOwner?
    init(
        picker: CameraPicker, value: String, write: PTPCameraPropertyWrite,
        admission: NikonCommandAdmission? = nil,
        completion: ((Bool) -> Void)? = nil, gyroRestore: Bool? = nil,
        intervalOwner: NikonCommandOwner? = nil
    ) {
        self.picker = picker
        self.value = value
        self.write = write
        self.admission = admission
        self.completion = completion
        self.gyroRestore = gyroRestore
        self.intervalOwner = intervalOwner
    }

    var property: PTPPropertyCode { write.property }

    enum Feedback {
        case message(String)
        case notice(String)
    }

    /// The body's own slot and focus mode take precedence over the requested labels.
    func feedback(
        _ readback: NikonPropertyWriteQueue.Readback, display: PTPCameraPropertySnapshot
    ) -> Feedback {
        if let gyroRestore {
            return .message(
                !readback.confirmed
                    ? localized("Gyro: stabilization change was not confirmed")
                    : gyroRestore ? localized("Gyro: IBIS restored") : localized("Gyro: IBIS OFF"))
        }
        switch property {
        case .movieTVLockSetting:
            return .message(
                write.data.first == 0
                    ? localized("Shutter control unlocked on camera.")
                    : localized("Shutter control locked on camera."))
        case .movieShutterMode:
            return .message("Shutter mode set to \(value.lowercased()).")
        case .movieISOAutoControl, .stillISOAutoControl:
            return .message(
                value == "Auto On" ? localized("ISO set to Auto.") : localized("ISO set to Manual.")
            )
        case .movieFocusMode:
            return .message(focusModeWriteMessage(requested: value, reported: display.focusMode))
        case .movieAFSpeed:
            return .message("AF speed set to \(value).")
        case .movieAFSpeedWhenToApply:
            let when = value == "Always" ? "always" : localized("only while recording")
            return .message("AF speed applies \(when).")
        case .movieAFTrackingSensitivity:
            return .message("AF tracking sensitivity set to \(value).")
        case .hiResZoom:
            return .message("Hi-Res Zoom set to \(value).")
        case .timeCodeOrigin:
            return .message(
                NikonTimecodeOrigin(label: value) == .reset
                    ? localized("Timecode reset to 00:00:00:00.")
                    : localized("Timecode origin set to \(value)."))
        case .movieRecordDestination:
            let landed = display.movieRecordSlot.map(NikonCardSlots.label(slot:))
            return .message("Video records to \(landed ?? value).")
        default:
            if NikonTimecodeSettings.properties.contains(property) {
                return .message("Timecode set to \(value).")
            }
            if readback.keptOldValue {
                return .notice(ControlRefusal.notApplied.notice(setting: picker.title))
            }
            return .message("\(picker.title) set to \(value).")
        }
    }

    /// Only a general control refusal can lock a picker or offer a switch to remote mode.
    enum Failure {
        case shutterLock(String)
        case exposureSetting(String)
        case cameraState(String)
        case zoom(String)
        case recordSlot
        case control
    }

    func failure(hiResZoom: String?) -> Failure {
        switch property {
        case .movieTVLockSetting:
            return .shutterLock(
                write.data.first == 1
                    ? localized("Could not lock shutter control on camera.")
                    : localized("Could not unlock shutter control on camera."))
        case .movieShutterMode: return .exposureSetting(localized("Shutter mode"))
        case .movieBaseISO: return .exposureSetting(localized("ISO base"))
        case .liveViewZoomArea: return .cameraState("The camera did not change Punch.")
        case .hiResZoom: return .zoom(NikonHiResZoom.refusedReason)
        case .movieRecordDestination: return .recordSlot
        default:
            if NikonMovieAutofocus.properties.contains(property) {
                return .cameraState(NikonMovieAutofocus.refusedMessage)
            }
            if let reason = NikonHiResZoom.lockedReason(for: property, hiResZoom: hiResZoom) {
                return .zoom(reason)
            }
            if NikonTimecodeSettings.properties.contains(property) {
                return .cameraState(NikonTimecodeSettings.refusedMessage)
            }
            return .control
        }
    }

    /// Access denied is a lock only when the shutter lock readback says so. A camera dial
    /// owns its setting only in PC camera mode on bodies with that restriction.
    func refusal(
        _ error: any Error, display: PTPCameraPropertySnapshot, remoteMode: Bool, cameraName: String
    ) -> ControlRefusal? {
        ControlRefusal(
            nikonError: error,
            controlLockEngaged: (property == .movieShutterSpeed || property == .movieShutterAngle)
                && display.shutterLocked == true,
            dialOwned: !remoteMode
                && NikonPCCameraMode.isDialOwned(property.rawValue, cameraName: cameraName))
    }

    func failureNotice(
        _ refusal: ControlRefusal?, setting: String, reportedFocus: String?
    ) -> String {
        if property == .movieFocusMode {
            return focusModeWriteFailureMessage(requested: value, reported: reportedFocus)
        }
        return refusal?.notice(setting: setting)
            ?? localized("\(setting): The change did not reach the camera.")
    }

    private func focusModeWriteMessage(requested: String, reported: String?) -> String {
        if PTPCameraPropertyDecoders.isMovieFocusManual(reported),
            !PTPCameraPropertyDecoders.isMovieFocusManual(requested)
        {
            return
                "Camera stayed in manual focus after selecting \(requested). Rotate the lens focus ring back to AF, then try again."
        }
        if let reported, reported != requested {
            return localized("FOCUS is \(reported) (requested \(requested)).")
        }
        return localized("FOCUS set to \(requested).")
    }

    private func focusModeWriteFailureMessage(requested: String, reported: String?) -> String {
        if PTPCameraPropertyDecoders.isMovieFocusManual(reported),
            !PTPCameraPropertyDecoders.isMovieFocusManual(requested)
        {
            return
                "FOCUS \(requested) was rejected: the lens focus ring has the camera in manual focus. Rotate it back to AF and try again."
        }
        if let reported {
            return localized("FOCUS \(requested) was rejected by the camera (still \(reported)).")
        }
        return localized("FOCUS \(requested) was rejected by the camera.")
    }
}
