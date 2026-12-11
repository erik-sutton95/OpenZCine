import Foundation

// The shared stored-LUT value and folder index, re-exported so the Runner and tests keep importing
// OpenZCineCore only. The RED default pick and preset naming below stay Nikon's.
@_exported import enum OpenCineMedia.CustomLUTIndex
@_exported import struct OpenCineMedia.StoredCustomLUT

/// RED download policy for the LUT library: the default IPP2 preset of a freshly imported set.
public enum LUTLibraryIndex {
    /// RED's default output transform from a downloaded set (#426): Rec.709 BT.1886, medium
    /// contrast, medium highlight roll-off (`R_2_Medium`, `MEDIUM_HIGHLIGHT`). Then the plain soft
    /// roll-off (`R_3_Soft`, not `R_4_VerySoft`), then any medium-contrast Rec.709, any Rec.709 and
    /// any preset. Android `defaultRedLutEntry` applies the same order to the same names.
    public static func defaultRedLUT(from luts: [StoredCustomLUT]) -> StoredCustomLUT? {
        func has(_ lut: StoredCustomLUT, _ needle: String) -> Bool {
            lut.fileName.uppercased().contains(needle)
        }
        let rec709 = luts.filter { has($0, "REC709") || has($0, "REC.709") }
        let medium = rec709.filter { has($0, "MEDIUM_CONTRAST") || has($0, "MEDIUM CONTRAST") }
        let mediumRollOff = medium.first { lut in
            has(lut, "R_2_MEDIUM") || has(lut, "MEDIUM_HIGHLIGHT") || has(lut, "MEDIUM HIGHLIGHT")
        }
        let softMedium = medium.first {
            has($0, "SOFT") && !has($0, "VERYSOFT") && !has($0, "VERY_SOFT")
        }
        return mediumRollOff ?? softMedium ?? medium.first ?? rec709.first ?? luts.first
    }
}

/// Compact labels for RED's verbose IPP2 preset file names, e.g.
/// `RWG_Log3G10 to REC2020_BT1886 with HIGH_CONTRAST and MEDIUM_SOFT_HIGHLIGHT.cube`
/// → `Rec.2020 · High · Medium soft`. Every IPP2 preset shares the `RWG_Log3G10 to …` source
/// transform, so it's dropped; the output color space, contrast, and highlight roll-off are kept
/// and tidied. Falls back to the bare stem when a name doesn't match the pattern.
public enum RedPresetName {
    public static func short(_ fileName: String) -> String {
        var stem = fileName
        if stem.lowercased().hasSuffix(".cube") { stem = String(stem.dropLast(5)) }
        // Drop the source transform prefix (`RWG_Log3G10 to `) — common to every preset.
        if let toRange = stem.range(of: " to ") {
            stem = String(stem[toRange.upperBound...])
        }
        let segments = stem.components(separatedBy: " with ")
        let output = prettyOutput(segments[0])
        guard segments.count > 1 else { return output.isEmpty ? stem : output }
        let look =
            segments[1]
            .components(separatedBy: " and ")
            .map(prettyLook)
            .filter { !$0.isEmpty }
            .joined(separator: " · ")
        if output.isEmpty { return look.isEmpty ? stem : look }
        return look.isEmpty ? output : "\(output) · \(look)"
    }

    /// `REC2020_BT1886` → `Rec.2020`; `REC2020_BT2020_PQ` → `Rec.2020 PQ`. Standard SDR display
    /// curves are implied and dropped; non-standard ones (PQ/HLG) are kept.
    private static func prettyOutput(_ raw: String) -> String {
        var parts: [String] = []
        for token in raw.components(separatedBy: "_") {
            switch token.uppercased() {
            case "REC709": parts.append("Rec.709")
            case "REC2020": parts.append("Rec.2020")
            case "REC601": parts.append("Rec.601")
            case "BT1886", "BT2020", "GAMMA24", "": break
            case "PQ": parts.append("PQ")
            case "HLG": parts.append("HLG")
            default: parts.append(token.capitalized)
            }
        }
        return parts.joined(separator: " ")
    }

    /// `HIGH_CONTRAST` → `High`; `R_1_Hard size_33 v1.13` → `Hard`; `R_4_VerySoft …` → `Very soft`.
    /// Drops the redundant `contrast`/`highlight` words, RED's `R_<n>` rolloff index, and the shared
    /// `size_<n> v<x>` metadata, then tidies the remaining descriptor.
    private static func prettyLook(_ raw: String) -> String {
        // Drop the trailing `size_33 v1.13` metadata common to every preset.
        var segment = raw
        if let sizeRange = segment.range(of: " size", options: .caseInsensitive) {
            segment = String(segment[..<sizeRange.lowerBound])
        }
        let descriptors =
            segment
            .split(whereSeparator: { $0 == "_" || $0 == " " })
            .map(String.init)
            .filter { word in
                let lower = word.lowercased()
                return lower != "contrast" && lower != "highlight" && lower != "r"
                    && Int(word) == nil
            }
            .map(normalizeWord)
        return descriptors.joined(separator: " ")
    }

    /// `HIGH` → `High` (sentence-case an all-caps token); `VerySoft` → `Very soft` (split camel
    /// case); `Hard` → `Hard`.
    private static func normalizeWord(_ word: String) -> String {
        if word == word.uppercased() {
            return word.prefix(1).uppercased() + word.dropFirst().lowercased()
        }
        var spaced = ""
        for (index, character) in word.enumerated() {
            if index > 0 && character.isUppercase { spaced += " " }
            spaced.append(index > 0 ? Character(character.lowercased()) : character)
        }
        return spaced
    }
}
