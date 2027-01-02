/// YCbCr code-value conversion for eight-bit HDMI capture. Mirrors OpenCineApple's
/// CaptureFrameColorimetry when the adapter receives planes instead of a CVPixelBuffer.
public enum CaptureColorConversion {
    /// Matrix tags transported by the Android capture adapter.
    public enum Standard: Int, Sendable {
        case unspecified = 0
        case bt601 = 1
        case bt709 = 2
        case bt2020 = 3
    }

    /// Returns the luma offset and five Q14 multipliers (Y, R/Cr, G/Cb, G/Cr, B/Cb).
    /// The UVC default 601 tag is unreliable on HD. Range is independent of the matrix.
    public static func coefficients(height: Int, standard: Standard, fullRange: Bool) -> [Int] {
        let kr: Double
        let kb: Double
        switch standard {
        case .bt2020: (kr, kb) = (0.2627, 0.0593)
        case .bt709: (kr, kb) = (0.2126, 0.0722)
        case .bt601, .unspecified:
            (kr, kb) = height >= 720 ? (0.2126, 0.0722) : (0.299, 0.114)
        }
        let kg = 1 - kr - kb
        let chroma = fullRange ? 1 : 255.0 / 224
        let red = 2 * (1 - kr) * chroma
        let blue = 2 * (1 - kb) * chroma
        let weights = [fullRange ? 1 : 255.0 / 219, red, -blue * kb / kg, -red * kr / kg, blue]
        return [fullRange ? 0 : 16] + weights.map { Int(($0 * 16_384).rounded()) }
    }
}
