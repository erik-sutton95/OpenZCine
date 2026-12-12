import Foundation

/// A user-facing string from the app's String Catalog, `Localizable.xcstrings` (OpenCine S13-001,
/// docs/ui/localisation.md there). For the places that take a `String`; `Text("…")` and other
/// SwiftUI literals already read the app's catalog.
func localized(_ key: String.LocalizationValue) -> String {
    String(localized: key)
}
