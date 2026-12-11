import Foundation
import Testing

import enum OpenCineMedia.MonitorTransfer

@testable import OpenZCineCore

@Suite("Exposure scale conversions")
struct ExposureScaleTests {
    // Anchors from the R3D NE zebra datasheet (raw Log3G10: mid grey at native ≈85 → IRE 33; highlight
    // clip at native ≈180 (base ISO 800) → clip IRE = 180/2.55).

    @Test("Black and the highlight clip pin to the ends of the reference scale")
    func referenceIREEndpoints() {
        #expect(ExposureScale.referenceIRE(signalNative: 0, curve: .redLog3G10) == 0)
        // The clip threshold (native ≈180 at base ISO 800) → reference 100; above it stays pinned.
        #expect(abs(ExposureScale.referenceIRE(signalNative: 180, curve: .redLog3G10) - 100) < 0.05)
        #expect(ExposureScale.referenceIRE(signalNative: 255, curve: .redLog3G10) == 100)
    }

    @Test("Mid grey follows the linear black-to-clip monitoring axis")
    func referenceIREMidGrey() {
        let mapping = ExposureSignalMapping(curve: .redLog3G10)
        // Nikon datasheet: 18% grey → native 85. The normalized display does not pretend this is
        // diffuse 18 IRE; it places the code linearly between log black and current clip.
        let ire = ExposureScale.referenceIRE(signalNative: 85, curve: .redLog3G10)
        #expect(abs(ire - mapping.middleGrayPercent) < 0.01)
        #expect(abs(ire - 39.35) < 0.1)
    }

    @Test("A value above mid grey scales linearly toward clip")
    func referenceIREAboveMidGrey() {
        let mapping = ExposureSignalMapping(curve: .redLog3G10)
        let ire = ExposureScale.referenceIRE(signalNative: 120.4875, curve: .redLog3G10)
        #expect(abs(ire - mapping.monitorPercent(signalNative: 120.4875)) < 0.001)
    }

    @Test("A highlight below the clip threshold is not pinned to clip")
    func midHighlightIsNotClip() {
        // native 150 sits below the ≈180 clip → a bright highlight, not blown.
        let ire = ExposureScale.referenceIRE(signalNative: 150, curve: .redLog3G10)
        #expect(ire > ExposureSignalMapping(curve: .redLog3G10).middleGrayPercent)
        #expect(ire < 100)
    }

    @Test("signalNative inverts referenceIRE")
    func signalNativeRoundTrip() {
        #expect(
            abs(ExposureScale.signalNative(referenceIRE: 100, curve: .redLog3G10) - 180) < 0.05)
        // Full round-trip through both directions.
        let native = 150.0
        let ire = ExposureScale.referenceIRE(signalNative: native, curve: .redLog3G10)
        let back = ExposureScale.signalNative(referenceIRE: ire, curve: .redLog3G10)
        #expect(abs(back - native) < 0.01)
    }

    @Test("N-Log curve uses its own mid grey and clip anchors")
    func nikonNLogAnchors() {
        // Nikon specification: 18% grey → canonical 10-bit code ≈372.03 (legal IRE ≈35.16).
        let middleGrayNative = ExposureToneCurve.nikonNLog.encode(linearLight: 0.18) * 255
        let ire = ExposureScale.referenceIRE(
            signalNative: middleGrayNative, curve: .nikonNLog)
        let mapping = ExposureSignalMapping(curve: .nikonNLog)
        #expect(abs(ire - mapping.middleGrayPercent) < 0.01)
        #expect(abs(ire - 30.12) < 0.1)
        #expect(abs(middleGrayNative - (372.032 / 1023 * 255)) < 0.01)
    }

    @Test("Waveform level is the normalized signal percentage")
    func waveformLevelAnchors() {
        #expect(ExposureScale.waveformLevel(referenceIRE: 0) == 0)
        #expect(abs(ExposureScale.waveformLevel(referenceIRE: 18) - 0.18) < 0.0001)
        #expect(ExposureScale.waveformLevel(referenceIRE: 100) == 1)
        #expect(abs(ExposureScale.waveformLevel(referenceIRE: 59) - 0.59) < 0.0001)
    }

    @Test("Out-of-range inputs clamp")
    func clamping() {
        #expect(ExposureScale.referenceIRE(signalNative: -20, curve: .redLog3G10) == 0)
        #expect(ExposureScale.referenceIRE(signalNative: 999, curve: .redLog3G10) == 100)
        #expect(ExposureScale.waveformLevel(referenceIRE: -5) == 0)
        #expect(ExposureScale.waveformLevel(referenceIRE: 250) == 1)
    }

    @Test("Legal black sits below the Log3G10 toe floor and reads as crush (reference 0)")
    func legalBlackCrushesOnLogFeed() {
        // Studio-swing legal black (native 16) is *below* Log3G10 true black (native ≈23), so on the
        // log feed it pins to reference 0. The old sub-floor tier used to lift it to ~5 IRE.
        let ire = ExposureScale.referenceIRE(
            signalNative: StudioSwing.legalBlackNative, curve: .redLog3G10)
        #expect(ire == 0)
    }

    @Test("referenceIRE is monotonic non-decreasing across the whole native range")
    func referenceIREMonotonic() {
        // A brighter pixel must never read lower on the scope than a darker one — the old non-monotonic
        // legal-black bump crushed a darkened log feed into a flat line lifted off zero.
        for curve in [ExposureToneCurve.redLog3G10, .nikonNLog] {
            var previous = -1.0
            for native in 0...255 {
                let ire = ExposureScale.referenceIRE(signalNative: Double(native), curve: curve)
                #expect(
                    ire >= previous - 1e-9, "native \(native) read lower than native \(native - 1)")
                previous = ire
            }
        }
    }

    @Test("The feed's blackest pixel (Log3G10 true black) reaches the very bottom")
    func trueBlackReachesFloor() {
        // Log3G10 encode(0.0) ≈ native 23.3; the toe floor must map to reference 0 so a darkened /
        // ND'd scene crushes at the very bottom instead of a lifted flat line ~9.5% up the scope.
        let trueBlackNative = ExposureToneCurve.redLog3G10.encode(linearLight: 0) * 255
        #expect(abs(trueBlackNative - 23.3) < 0.5)
        #expect(ExposureScale.referenceIRE(signalNative: 23, curve: .redLog3G10) == 0)
        #expect(
            ExposureScale.referenceIRE(signalNative: trueBlackNative, curve: .redLog3G10) < 0.01)
        // Just above the toe, values rise off the floor (monotonic ramp toward mid grey).
        #expect(ExposureScale.referenceIRE(signalNative: 40, curve: .redLog3G10) > 0)
    }

    @Test("Z-stop placement round-trips through normalized signal percentage")
    func zStopReferenceIRE() {
        let mapping = ExposureSignalMapping(curve: .redLog3G10)
        #expect(
            abs(
                ExposureScale.referenceIRE(zStop: 0, curve: .redLog3G10)
                    - mapping.middleGrayPercent) < 0.05)
        #expect(abs(ExposureScale.signalNative(zStop: 0, curve: .redLog3G10) - 85) < 0.5)
        let plusOne = ExposureScale.referenceIRE(zStop: 1, curve: .redLog3G10)
        let minusTwo = ExposureScale.referenceIRE(zStop: -2, curve: .redLog3G10)
        #expect(plusOne > mapping.middleGrayPercent)
        #expect(minusTwo < mapping.middleGrayPercent)
        #expect(plusOne > minusTwo)
        // Round-trip: native from z-stop → reference IRE lands on the same z-stop band centre.
        for z in [-2.0, -1.0, 0.0, 1.0, 2.0] {
            let native = ExposureScale.signalNative(zStop: z, curve: .redLog3G10)
            let ire = ExposureScale.referenceIRE(signalNative: native, curve: .redLog3G10)
            let back = ExposureScale.signalNative(
                referenceIRE: ire, curve: .redLog3G10)
            #expect(abs(back - native) < 1.0)
        }
    }

    @Test("Published transfer-function anchors stay exact for both log curves")
    func publishedCurveAnchors() {
        let red = ExposureToneCurve.redLog3G10
        #expect(abs(red.encode(linearLight: 0) - 0.091551) < 0.000001)
        #expect(abs(red.encode(linearLight: 0.18) - (1.0 / 3.0)) < 0.000001)
        #expect(abs(red.decode(encodedValue: 1.0 / 3.0) - 0.18) < 0.00001)
        #expect(abs(red.signalIRE(encodedValue: 1.0 / 3.0) - 33.3333) < 0.001)

        let nLog = ExposureToneCurve.nikonNLog
        let middleGray = nLog.encode(linearLight: 0.18)
        #expect(abs(middleGray * 1023 - 372.032) < 0.01)
        #expect(abs(nLog.decode(encodedValue: middleGray) - 0.18) < 0.00001)
        #expect(abs(nLog.middleGrayIRE - 35.163) < 0.01)
        #expect(abs(nLog.blackIRE - 7.218) < 0.01)
    }

    @Test("The full RED 915-0187 Rev C Log3G10 mapping table reproduces exactly")
    func redWhitePaperMappingTable() {
        // "LOG3G10 MAPPING VALUES", page 5: input linear light → encoded value.
        let table: [(linear: Double, encoded: Double)] = [
            (-0.010000, 0.000000),
            (0.000000, 0.091551),
            (0.180000, 0.333333),
            (1.000000, 0.493449),
            (184.322, 1.000000),
        ]
        for row in table {
            #expect(
                abs(ExposureToneCurve.redLog3G10.encode(linearLight: row.linear) - row.encoded)
                    < 0.000005)
        }
    }

    @Test("N-Log spec v1.0.0 segments meet continuously at the published branch point")
    func nLogSpecBranchContinuity() {
        // Nikon N-Log Specification 1.0.0 §2: encode switches segments at reflectance 0.328
        // (decode at 10-bit code 452). Both sides must agree at the boundary and zero light
        // must land at the documented ≈127 code toe.
        let nLog = ExposureToneCurve.nikonNLog
        let cubeSide = 650.0 * pow(0.328 + 0.0075, 1.0 / 3.0)
        let logSide = 150.0 * log(0.328) + 619.0
        #expect(abs(cubeSide - logSide) < 0.15)
        #expect(abs(nLog.encode(linearLight: 0) * 1023 - 127.2) < 0.1)
        // Decode branch point: code 452 through the log segment ≈ the cube segment's value.
        let below = nLog.decode(encodedValue: 451.9 / 1023)
        let above = nLog.decode(encodedValue: 452.1 / 1023)
        #expect(abs(below - above) < 0.001)
    }

    @Test("Minus five through plus five stops round-trip through each published curve")
    func zStopRoundTripsBothCurves() {
        for curve in ExposureToneCurve.allCases {
            // Display-referred curves carry finite headroom (sRGB clips at display white,
            // HLG at its signal peak) — stops beyond it clamp by design and cannot
            // round-trip, so each curve is exercised across its own representable range.
            let maxStop = log2(curve.decode(encodedValue: 1) / 0.18)
            for stop in -5...5 where Double(stop) <= maxStop + 0.0001 {
                let native = ExposureScale.signalNative(zStop: Double(stop), curve: curve)
                let decoded = ExposureScale.zStop(signalNative: native, curve: curve)
                #expect(abs(decoded - Double(stop)) < 0.0001)
            }
        }
    }

    @Test("Broadcast IRE conversion remains available as a diagnostic utility")
    func zebraSignalNativeMatchesBroadcastCode() {
        #expect(abs(ExposureScale.zebraSignalNative(signalIRE: 55) - 140.25) < 0.01)
        #expect(abs(ExposureScale.zebraSignalNative(signalIRE: 95) - 242.25) < 0.01)
        let monitoringNative = ExposureScale.signalNative(
            monitorPercent: 55, mapping: ExposureSignalMapping(curve: .redLog3G10))
        #expect(monitoringNative != ExposureScale.zebraSignalNative(signalIRE: 55))
    }

    @Test("The log black floor anchors the bottom of the scale, not native 0")
    func blackFloorAnchorsBottom() {
        for curve in [ExposureToneCurve.redLog3G10, .nikonNLog] {
            let floorCode = curve.encode(linearLight: 0) * 255
            // The camera's blackest pixel (the log toe floor) now lands on reference 0 — it used to
            // sit ~5–10% up the scale, so the scopes never reached true black.
            #expect(abs(ExposureScale.referenceIRE(signalNative: floorCode, curve: curve)) < 0.01)
            // The inverse puts reference 0 back at the floor code, well above native 0.
            #expect(
                abs(ExposureScale.signalNative(referenceIRE: 0, curve: curve) - floorCode) < 0.01)
            #expect(ExposureScale.signalNative(referenceIRE: 0, curve: curve) > 10)
            // Anything below the floor still pins to 0; mid grey follows the linear signal axis.
            #expect(ExposureScale.referenceIRE(signalNative: 0, curve: curve) == 0)
            let mapping = ExposureSignalMapping(curve: curve)
            #expect(
                abs(
                    ExposureScale.referenceIRE(
                        signalNative: curve.encode(linearLight: 0.18) * 255, curve: curve)
                        - mapping.middleGrayPercent)
                    < 0.01)
        }
    }

    @Test("R3D NE warning endpoint follows Nikon's low and high base ISO tables")
    func r3DWarningTable() {
        #expect(R3DNEHighlightWarning.nativeCode(iso: 200, baseISO: "Low") == 145)
        #expect(R3DNEHighlightWarning.nativeCode(iso: 800, baseISO: "Low") == 180)
        #expect(R3DNEHighlightWarning.nativeCode(iso: 3_200, baseISO: "Low") == 215)
        #expect(R3DNEHighlightWarning.nativeCode(iso: 1_600, baseISO: "High") == 145)
        #expect(R3DNEHighlightWarning.nativeCode(iso: 6_400, baseISO: "High") == 180)
        #expect(R3DNEHighlightWarning.nativeCode(iso: 25_600, baseISO: "High") == 215)
    }

    @Test("Camera mapping expands every R3D clip warning to 100 percent")
    func r3DMonitoringExpansion() {
        for (iso, expectedClip) in [(200 as UInt32, 145.0), (800, 180.0), (3_200, 215.0)] {
            let mapping = ExposureSignalMapping.camera(
                codec: "R3D NE", movieTone: .log3G10, iso: iso, baseISO: "Low")
            #expect(mapping.clipNative == expectedClip)
            #expect(mapping.monitorPercent(signalNative: expectedClip) == 100)
            #expect(mapping.monitorPercent(signalNative: mapping.blackNative) == 0)
        }
    }

    @Test("N-Log low ISO clip reductions use Nikon's published native codes")
    func nLogLowISOClips() {
        #expect(
            ExposureSignalMapping.camera(codec: "N-Log", movieTone: .nLog, iso: 200, baseISO: nil)
                .clipNative == 200)
        for iso: UInt32 in [400, 500, 640] {
            #expect(
                ExposureSignalMapping.camera(
                    codec: "N-Log", movieTone: .nLog, iso: iso, baseISO: nil
                ).clipNative
                    == 230)
        }
        #expect(
            abs(
                ExposureSignalMapping.camera(
                    codec: "N-Log", movieTone: .nLog, iso: 800, baseISO: nil
                ).clipNative
                    - 940.0 / 1023.0 * 255) < 0.001)
    }

    @Test("sRGB stills curve hits the IEC 61966-2-1 reference points")
    func srgbReferencePoints() {
        let curve = ExposureToneCurve.srgb
        #expect(abs(curve.encode(linearLight: 0.18) - 0.46136) < 0.0005)
        #expect(curve.encode(linearLight: 0) == 0)
        #expect(abs(curve.encode(linearLight: 1) - 1) < 0.0001)
        // Display-referred: no headroom above display white.
        #expect(abs(curve.encode(linearLight: 2) - 1) < 0.0001)
        #expect(abs(curve.decode(encodedValue: curve.encode(linearLight: 0.5)) - 0.5) < 0.0001)
    }

    @Test("HLG stills curve places BT.2408 reflectances on the BT.2100 signal")
    func hlgReferencePoints() {
        let curve = ExposureToneCurve.hlg
        #expect(abs(curve.encode(linearLight: 1) - 0.75) < 0.001)  // diffuse white
        #expect(abs(curve.encode(linearLight: 0.18) - 0.3783) < 0.001)  // 18% grey
        #expect(curve.encode(linearLight: 0) == 0)
        #expect(abs(curve.decode(encodedValue: curve.encode(linearLight: 0.18)) - 0.18) < 0.0005)
        // Signal peak decodes to ≈3.77× diffuse white — the preview's specular headroom.
        #expect(abs(curve.decode(encodedValue: 1) - 3.774) < 0.01)
    }

    @Test("Rec.709 movie curve hits the BT.709 reference points")
    func rec709ReferencePoints() {
        let curve = ExposureToneCurve.rec709
        #expect(abs(curve.encode(linearLight: 0.18) - 0.4090) < 0.0005)
        #expect(curve.encode(linearLight: 0) == 0)
        #expect(abs(curve.encode(linearLight: 1) - 1) < 0.0001)
        #expect(abs(curve.decode(encodedValue: curve.encode(linearLight: 0.5)) - 0.5) < 0.0001)
    }

    @Test("SDR and HLG movies are measured on their own display-referred curves")
    func movieToneMapping() {
        let sdr = ExposureSignalMapping.camera(
            codec: "H.265 10-bit", movieTone: .sdr, iso: 800, baseISO: nil)
        #expect(sdr.curve == .rec709)
        #expect(sdr.clipNative == 255)
        #expect(sdr.blackNative == 0)
        // 18% grey lands where Rec.709 puts it, not at N-Log's ≈31%.
        #expect(abs(sdr.middleGrayPercent - 40.9) < 0.1)
        let hlg = ExposureSignalMapping.camera(
            codec: "ProRes 422 HQ", movieTone: .hlg, iso: 800, baseISO: nil)
        #expect(hlg.curve == .hlg)
        #expect(hlg.clipNative == 255)
        // N-Log keeps its ISO-dependent clip once the body reports the tone.
        let nLog = ExposureSignalMapping.camera(
            codec: "N-RAW", movieTone: .nLog, iso: 200, baseISO: nil)
        #expect(nLog.curve == .nikonNLog)
        #expect(nLog.clipNative == 200)
        // No codec, no tone: the shared N-Log fallback.
        #expect(
            ExposureSignalMapping.camera(codec: nil, movieTone: nil, iso: nil, baseISO: nil).curve
                == .nikonNLog)
    }

    @Test("Stills mapping follows the reported tone mode and treats full code as clip")
    func stillsMappingSelection() {
        #expect(ExposureSignalMapping.stills(toneMode: "HLG").curve == .hlg)
        #expect(ExposureSignalMapping.stills(toneMode: "SDR").curve == .srgb)
        // Bodies without the property never fill the snapshot field: SDR.
        #expect(ExposureSignalMapping.stills(toneMode: nil).curve == .srgb)
        for mapping in [ExposureSignalMapping.stills(toneMode: nil), .stills(toneMode: "HLG")] {
            #expect(mapping.clipNative == 255)
            #expect(mapping.blackNative == 0)
            #expect(mapping.monitorPercent(signalNative: 255) == 100)
        }
    }

    @Test("Each camera curve names its shared transfer and ceiling")
    func sharedSignal() {
        let pairs: [(ExposureToneCurve, MonitorTransfer)] = [
            (.redLog3G10, .log3G10), (.nikonNLog, .nlog), (.rec709, .rec709), (.srgb, .srgb),
            (.hlg, .hdr),
        ]
        for (curve, transfer) in pairs { #expect(curve.monitorTransfer == transfer) }
        func r3d(_ iso: UInt32) -> Int {
            ExposureSignalMapping.camera(
                codec: "R3D NE", movieTone: .log3G10, iso: iso, baseISO: nil
            ).clipByte
        }
        #expect(r3d(800) == 180)
        #expect(r3d(3200) == 215)
        #expect(ExposureSignalMapping(curve: .nikonNLog).clipByte == 234)
    }

    @Test("Native zebra codes are the shared zebra's codes on the camera's ceiling")
    func zebraNativeUnit() {
        let mapping = ExposureSignalMapping(curve: .redLog3G10)
        let unit = AssistConfiguration.Zebra.Unit.native
        // 0 is log black (Log3G10 native 23), 100 the clip warning code.
        #expect(unit.displayValue(for: 0, mapping: mapping) == 23)
        #expect(unit.displayValue(for: 100, mapping: mapping) == 180)
        for code in [40, 85, 128, 170] {
            let percent = unit.monitorPercent(fromDisplay: code, mapping: mapping)
            #expect(unit.displayValue(for: percent, mapping: mapping) == code)
        }
        #expect(unit.monitorPercent(fromDisplay: 255, mapping: mapping) == 100)
    }

    /// Issue #393: N-Log white is assumed to be code 234, so a highlight zebra typed as 245 to
    /// match the camera snapped back to 234. The highlight threshold now reaches code 255.
    @Test("A native highlight zebra above N-Log white keeps the typed code")
    func nativeHighlightZebraReachesAboveNLogWhite() {
        let mapping = ExposureSignalMapping.camera(
            codec: "N-Log", movieTone: .nLog, iso: 800, baseISO: nil)
        #expect(mapping.clipByte == 234)
        let unit = AssistConfiguration.Zebra.Unit.native
        for code in [235, 240, 245, 250, 255] {
            let percent = unit.monitorPercent(fromDisplay: code, mapping: mapping, highlight: true)
            #expect(percent > 100, "\(code) is above N-Log white")
            #expect(unit.displayValue(for: percent, mapping: mapping, highlight: true) == code)
        }
        for code in [40, 120, 200, 234] {
            let percent = unit.monitorPercent(fromDisplay: code, mapping: mapping, highlight: true)
            #expect(percent == unit.monitorPercent(fromDisplay: code, mapping: mapping))
            #expect(unit.displayValue(for: percent, mapping: mapping, highlight: true) == code)
        }
        // Midtone keeps the 0 to 100 axis: a code above white still reads as white.
        #expect(unit.monitorPercent(fromDisplay: 245, mapping: mapping) == 100)
        // IRE stays the 0 to 100 black-to-white scale; a threshold above white reads as 100.
        let above = unit.monitorPercent(fromDisplay: 245, mapping: mapping, highlight: true)
        let ire = AssistConfiguration.Zebra.Unit.ire
        #expect(ire.displayValue(for: above, mapping: mapping, highlight: true) == 100)
    }

    @Test("The highlight mapping reaches code 255 through the headroom above the clip")
    func highlightMappingReachesTheFullCodeRange() {
        let mapping = ExposureSignalMapping.camera(
            codec: "N-Log", movieTone: .nLog, iso: 800, baseISO: nil)
        let top = 100 + 100 * 0.05 / 0.9  // code 255: the shared zebraHighlightCeilingPercent
        #expect(abs(mapping.highlightSignalNative(monitorPercent: top) - 255) < 1e-9)
        #expect(mapping.highlightSignalNative(monitorPercent: 400) == 255)
        for percent in [0.0, 42, 96, 100] {
            #expect(
                mapping.highlightSignalNative(monitorPercent: percent)
                    == mapping.signalNative(monitorPercent: percent))
        }
        for code in [236.0, 245, 255] {
            let percent = mapping.highlightMonitorPercent(signalNative: code)
            #expect(percent > 100)
            #expect(abs(mapping.highlightSignalNative(monitorPercent: percent) - code) < 1e-6)
        }
        #expect(
            mapping.highlightMonitorPercent(signalNative: 200)
                == mapping.monitorPercent(signalNative: 200))
        // A display-referred source already clips at 255: there is no headroom.
        let srgb = ExposureSignalMapping.stills(toneMode: nil)
        #expect(srgb.highlightSignalNative(monitorPercent: top) == 255)
        #expect(srgb.highlightMonitorPercent(signalNative: 255) == 100)
    }
}
