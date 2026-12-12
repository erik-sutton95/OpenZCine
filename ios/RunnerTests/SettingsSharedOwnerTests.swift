import Foundation
import MonitorPresentation
import MonitorUI
import OpenCineAppKit
import OpenCineAppKitApple
import OpenCineApple
import OpenCineCameraControls
import OpenCineCore
import OpenCineHostedAccessibility
import OpenZCineCore
import SwiftUI
import Testing
import UIKit

@testable import Runner

@MainActor @Suite(.serialized) struct SettingsSharedOwnerTests {
    @Test func camerasAndSettingsHonorTheForegroundWakePreference() {
        let storage = UserDefaults.standard
        let commonKeys = [
            "OpenZCine.KeepScreenAwake", "OpenZCine.RecordConfirmation", "OpenZCine.HapticsEnabled",
        ]
        let commonSaved = commonKeys.map { storage.object(forKey: $0) }
        let saved = storage.data(forKey: "operatorPreferences.v1")
        let previous = UIApplication.shared.isIdleTimerDisabled
        defer {
            for (key, value) in zip(commonKeys, commonSaved) {
                if let value {
                    storage.set(value, forKey: key)
                } else {
                    storage.removeObject(forKey: key)
                }
            }
            if let saved {
                storage.set(saved, forKey: "operatorPreferences.v1")
            } else {
                storage.removeObject(forKey: "operatorPreferences.v1")
            }
            UIApplication.shared.isIdleTimerDisabled = previous
        }
        let model = NativeAppModel()
        #expect(!model.isMonitorPresented)
        model.preferences.keepScreenAwake = true
        model.syncScreenWakePolicy()
        #expect(
            UIApplication.shared.isIdleTimerDisabled,
            "The foreground preference also applies on cameras and settings")
    }
}

extension SettingsSharedOwnerTests {
    @Test func rootPhaseSeedsTheInitialForegroundAndRestoresTheCurrentPreference() {
        let storage = UserDefaults.standard
        let commonKeys = [
            "OpenZCine.KeepScreenAwake", "OpenZCine.RecordConfirmation", "OpenZCine.HapticsEnabled",
        ]
        let commonSaved = commonKeys.map { storage.object(forKey: $0) }
        let saved = storage.data(forKey: "operatorPreferences.v1")
        let priorIdle = UIApplication.shared.isIdleTimerDisabled
        defer {
            for (key, value) in zip(commonKeys, commonSaved) {
                if let value {
                    storage.set(value, forKey: key)
                } else {
                    storage.removeObject(forKey: key)
                }
            }
            if let saved {
                storage.set(saved, forKey: "operatorPreferences.v1")
            } else {
                storage.removeObject(forKey: "operatorPreferences.v1")
            }
            UIApplication.shared.isIdleTimerDisabled = priorIdle
        }
        storage.removeObject(forKey: "operatorPreferences.v1")
        for key in commonKeys { storage.removeObject(forKey: key) }
        UIApplication.shared.isIdleTimerDisabled = false
        let model = NativeAppModel()
        #expect(model.preferences.keepScreenAwake)
        // The real root explicitly seeds its phase; ShellModel suppresses its initial true.
        model.syncScreenWakePolicy(sceneActive: true)
        #expect(UIApplication.shared.isIdleTimerDisabled)
        model.syncScreenWakePolicy(sceneActive: false)
        #expect(!UIApplication.shared.isIdleTimerDisabled)
        model.preferences.keepScreenAwake = false
        model.syncScreenWakePolicy(sceneActive: true)
        #expect(!UIApplication.shared.isIdleTimerDisabled)
        model.preferences.keepScreenAwake = true
        #expect(UIApplication.shared.isIdleTimerDisabled)
        model.syncScreenWakePolicy(sceneActive: false)
        #expect(!UIApplication.shared.isIdleTimerDisabled)
    }
}

/// A2-26, A2-27: Z's Licenses and NOTICE pages are the repository files shipped in the app
/// bundle; privacy and terms are Z's own text, readable without leaving the camera network.
extension SettingsSharedOwnerTests {
    @Test func legalPagesAreBundledAndReadableOffline() throws {
        let repository = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
        func text(_ path: String) throws -> String {
            try String(contentsOf: repository.appending(path: path), encoding: .utf8)
                .trimmingCharacters(in: .whitespacesAndNewlines)
        }
        for (copy, canonical) in [
            ("NOTICE", "NOTICE"), ("LICENSE", "LICENSE"),
            ("THIRD-PARTY-NOTICES", "THIRD-PARTY-NOTICES.md"),
        ] {
            let bundled = try #require(
                Bundle.main.url(forResource: copy, withExtension: "txt", subdirectory: "Legal"))
            #expect(
                try Data(contentsOf: bundled)
                    == Data(contentsOf: repository.appending(path: canonical)),
                "Legal/\(copy).txt is the repository file, staged at build time")
        }
        let legal = MonitorLegalDocuments.z
        let platform = try #require(MonitorPlatformLegalNotices.text)
        #expect(legal.notice == .text(try text("NOTICE")))
        #expect(
            legal.licenses
                == .text(
                    [try text("LICENSE"), try text("THIRD-PARTY-NOTICES.md"), platform]
                        .joined(separator: "\n\n")))
        guard case .text(let privacy) = legal.privacy, case .text(let terms) = legal.terms else {
            Issue.record("Privacy and terms are bundled text, not web pages: \(legal)")
            return
        }
        #expect(privacy.hasPrefix("OpenZCine "))
        #expect(
            privacy.contains("Sentry") && privacy.contains("Automatic error reports are optional"))
        #expect(privacy.hasSuffix(SupportLinkCatalog.privacy.absoluteString))
        // In-app privacy matches the website (2026-10-16).
        #expect(privacy.contains(MonitorSettingsCopy.reliabilityReportsPrivacy))
        #expect(privacy.contains("RED's IPP2 output presets page inside the app"))
        #expect(terms.hasPrefix("OpenZCine is free software under the Apache License 2.0."))
        #expect(terms.hasSuffix(SupportLinkCatalog.terms.absoluteString))
        #expect(!(privacy + terms).contains("\u{2014}"), "Operator copy never uses the em dash")
    }

    /// A2-27: Reporting Privacy from the report sheet and the first-launch consent opens the
    /// bundled page in the shared legal screen, never a web page that needs the internet.
    @Test func reportingPrivacyIsTheBundledPageInTheSharedLegalScreen() async throws {
        guard case .text(let privacy) = MonitorLegalDocuments.z.privacy else {
            Issue.record("Privacy is bundled text")
            return
        }
        let host = UIHostingController(rootView: ReliabilityDiagnostics.privacyPage(close: {}))
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 874, height: 402))
        window.rootViewController = host
        window.isHidden = false
        defer {
            window.isHidden = true
            window.rootViewController = nil
        }
        var label: String?
        for _ in 0..<200 where label == nil {
            host.view.layoutIfNeeded()
            label =
                HostedAccessibility.elements(in: host.view)
                .first { HostedAccessibility.identifier($0) == "legal.document.privacy" }?
                .accessibilityLabel
            if label == nil { try await Task.sleep(for: .milliseconds(25)) }
        }
        #expect(label == privacy)
    }
}

/// A2-35: Z composes the typed settings domains. It offers no originals caching, so that row is
/// an absent value, not a row hidden behind an empty help string. A2-31: the HDR panel is present.
extension SettingsSharedOwnerTests {
    @Test func settingsLeaveAbsentDomainsOutAndKeepTheSharedRows() async throws {
        let model = NativeAppModel()
        let original = model.preferences
        model.preferences = OperatorPreferences.defaults
        defer { model.preferences = original }
        var rows: [MonitorSettingsTab: [String]] = [:]
        for tab in [MonitorSettingsTab.link, .controls, .display, .storage, .system] {
            model.operatorSettingsTab = tab
            let host = UIHostingController(
                rootView: AnyView(OperatorSettingsPanel().environment(model)))
            let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 874, height: 2_000))
            window.rootViewController = host
            window.isHidden = false
            defer {
                window.isHidden = true
                window.rootViewController = nil
            }
            var tabs: [String] = []
            var titles: [String] = []
            var settled = 0
            for _ in 0..<200 {
                let previous = titles
                host.view.layoutIfNeeded()
                let elements = HostedAccessibility.elements(in: host.view)
                tabs = []
                titles = []
                for element in elements {
                    guard let id = HostedAccessibility.identifier(element) else { continue }
                    if id.hasPrefix("monitor.settings.tab."), !tabs.contains(id) { tabs.append(id) }
                    if id == "monitor.settings.row.title" || id == "monitor.settings.card.title" {
                        titles.append(element.accessibilityLabel ?? "")
                    }
                }
                settled = !tabs.isEmpty && !titles.isEmpty && titles == previous ? settled + 1 : 0
                if settled >= 3 { break }
                try await Task.sleep(for: .milliseconds(25))
            }
            #expect(tabs == MonitorSettingsTab.allCases.map { "monitor.settings.tab.\($0.id)" })
            rows[tab] = titles
        }
        #expect(
            [
                "Record confirmation", "Haptics", "Keep screen awake", "Bluetooth Remote Shutter",
                "Teleprompter",
            ]
            .allSatisfy { rows[.controls]?.contains($0) == true }, "\(rows[.controls] ?? [])")
        // The shared exposure and white balance presets card leads the Controls tab.
        #expect(
            rows[.controls]?.first == CameraSettingsPresetCopy.title, "\(rows[.controls] ?? [])")
        #expect(rows[.display]?.contains("HDR display") == true, "\(rows[.display] ?? [])")
        // A2-78: one Processing card, after the connection and before Your cameras, as in
        // Pocket and Insta, with the shared Feed Upscaler first.
        let link = rows[.link] ?? []
        let processing = try #require(link.firstIndex(of: "Processing"), "\(link)")
        let cameras = try #require(link.firstIndex(of: "Your cameras"), "\(link)")
        #expect(processing < cameras, "\(link)")
        // Two columns read row by row, so a neighbouring card's rows (Your cameras, Link Speed)
        // can sit between the two.
        let neighbours: Set = ["Your cameras", "Card Read Speed", "Test Link Speed"]
        #expect(
            link[(processing + 1)...].first { !neighbours.contains($0) } == "Feed Upscaler",
            "\(link)")
        // #464: the Link Speed card follows the connection, before Processing.
        let speed = try #require(link.firstIndex(of: "Link Speed"), "\(link)")
        #expect(speed < processing && link.contains("Test Link Speed"), "\(link)")
        #expect(
            rows[.storage]?.contains("Full Resolution Caching") == false, "\(rows[.storage] ?? [])")
        #expect(rows[.storage]?.contains("Clear Cache") == true, "\(rows[.storage] ?? [])")
        #expect(
            rows[.system]?.contains("Automatic error reports") == true, "\(rows[.system] ?? [])")
    }
}

/// The presets card stays out wherever the app refuses common setting writes: the demo here,
/// a relay watcher, a watcher holding control and a picture-only monitor by the same gate.
extension SettingsSharedOwnerTests {
    @Test func cameraPresetsCardLeavesTheDemoOut() {
        let model = NativeAppModel()
        #expect(model.cameraPresetsCard === model.cameraPresets)
        model.isDemoSession = true
        defer { model.isDemoSession = false }
        #expect(model.cameraPresetsCard == nil)
    }

    @Test(arguments: [true, false])
    func connectedUSBSetupUsesTheReportedModelForPresets(throughCamerasPage: Bool) async throws {
        let model = NativeAppModel()
        let host = "usb:SIMULATED-presets"
        let native = try await NativeCameraSession.establish(
            transport: LargeTransferTransport(operations: []),
            host: host, cameraName: "SIMULATED", requestPairing: false)
        let runtime = NikonMonitorRuntime(link: native)
        defer {
            model.shell.close()
            model.debugAttachMonitorRuntime(nil)
            model.debugAdoptEstablishedMediaSession(nil)
            native.close()
        }
        model.debugAdoptEstablishedMediaSession(native)
        model.debugAttachMonitorRuntime(runtime)
        let record = PTPIPSavedCameraRecord(
            host: host, displayName: "SIMULATED", transport: "USB-C", lastSeenAt: nil)
        model.savedCameras = [record]
        let saved = try #require(NikonSavedRecordsV0.cameras(from: model.savedCameras).first)
        #expect(saved.model.isEmpty)
        if throughCamerasPage {
            _ = model.shell
            model.cameras.onConnected(ConnectedCamera(saved: saved, session: runtime.session))
        } else {
            model.isMonitorPresented = true
        }

        let monitor = try #require(model.shell.monitor)
        #expect(monitor.session.id == runtime.session.id)
        #expect(monitor.camera.saved.id == saved.id)
        let integration = NikonCameraSession.integration.rawValue
        #expect(model.cameraPresets.scope == "\(integration)/\(native.identity.model)")
    }
}

/// A2-24: Report a problem opens the app root's report from every Settings host, standalone
/// included, so one presenter owns each draft and it outlives the camera session. Settings
/// presents no report sheet of its own.
extension SettingsSharedOwnerTests {
    @Test func settingsReportAlwaysOpensTheRootReport() async throws {
        let model = NativeAppModel()
        model.operatorSettingsTab = .system
        model.isStandaloneSettingsPresented = true
        defer {
            model.isStandaloneSettingsPresented = false
            model.isBugReportPresented = false
        }
        let host = UIHostingController(
            rootView: AnyView(OperatorSettingsPanel().environment(model)))
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 874, height: 2_000))
        window.rootViewController = host
        window.isHidden = false
        defer {
            window.isHidden = true
            window.rootViewController = nil
        }
        var open: NSObject?
        for _ in 0..<200 {
            host.view.layoutIfNeeded()
            open = HostedAccessibility.elements(in: host.view).first {
                HostedAccessibility.identifier($0) == "support.report.open"
            }
            if open != nil { break }
            try await Task.sleep(for: .milliseconds(25))
        }
        let report = try #require(open, "System shows Report a Problem")
        #expect(report.accessibilityActivate())
        #expect(model.isBugReportPresented, "The root report sheet is asked to present")
        #expect(host.presentedViewController == nil, "Settings presents no report sheet of its own")
    }
}

/// A2-31: Z's HDR display choice drives the shared HDR display owner the Metal feed, scopes and
/// chrome read, on the common preference key; screen capture drops it to SDR.
extension SettingsSharedOwnerTests {
    /// A Settings browser link goes through the shared handoff on the app's one hop: off the
    /// camera network it opens at once and holds nothing (Z adopts the shared owner).
    @Test func settingsBrowserLinksUseTheSharedHandoff() async {
        let model = NativeAppModel()
        let handoff: MonitorBrowserInternetHandoff<NikonHopRoute> = model.browserHandoff
        #expect(!model.isOnCameraAccessPoint)
        let prepared = await handoff.prepare(
            route: model.hopRoute(rehostActivePanel: false), admission: { true })
        #expect(prepared != nil)
        #expect(!handoff.isHolding)
        #expect(handoff.becameActive() == nil)
    }

    @Test func hdrDisplayDrivesTheSharedOwnerAndDropsWhileCaptured() {
        let saved = PreferencesStore.hdrDisplay
        defer {
            PreferencesStore.hdrDisplay = saved
            LiveHDRDisplay.app.setScreenCaptured(false)
            LiveHDRDisplay.app.setEnabled(saved)
        }
        let model = NativeAppModel()
        model.hdrDisplay = true
        #expect(PreferencesStore.hdrDisplay)
        #expect(UserDefaults.standard.bool(forKey: "OpenZCine.HDRDisplay"))
        #expect(
            LiveHDRDisplay.app.preferredEnabled && LiveHDRDisplay.app.isEnabled
                && model.hdrDisplayActive)
        model.screenCaptured = true
        #expect(!LiveHDRDisplay.app.isEnabled && !model.hdrDisplayActive)
        model.screenCaptured = false
        model.hdrDisplay = false
        #expect(!LiveHDRDisplay.app.preferredEnabled && !PreferencesStore.hdrDisplay)
    }
}

extension SettingsSharedOwnerTests {
    @Test func teleprompterPresentationKeepsTheExistingLiveFrameLeaseAndRecordingState() throws {
        let storage = UserDefaults.standard
        let keys = [
            "OpenZCine.teleprompter.backgroundOpacity", "OpenZCine.teleprompter.showsPreview",
        ]
        let saved = keys.map { storage.object(forKey: $0) }
        defer {
            for (key, value) in zip(keys, saved) {
                if let value {
                    storage.set(value, forKey: key)
                } else {
                    storage.removeObject(forKey: key)
                }
            }
        }
        let model = NativeAppModel()
        model.startDemoSession()
        model.liveFrameImage = UIGraphicsImageRenderer(size: CGSize(width: 2, height: 2)).image {
            context in
            UIColor.black.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 2, height: 2))
        }
        let source = try #require(model.liveFrameSource)
        let monitor = try #require(model.shell.monitor?.id)
        let recording = model.isRecording
        model.assist.teleprompterEnabled = true
        model.teleprompter.backgroundOpacity = 0.6
        model.teleprompter.showsPreview = false
        #expect(model.liveFrameSource === source && source.isActive)
        #expect(model.shell.monitor?.id == monitor)
        #expect(model.activePanel == nil && model.connection == .connected)
        #expect(model.isRecording == recording)
        model.assist.teleprompterEnabled = false
        #expect(model.liveFrameSource === source && source.isActive)
        #expect(model.shell.monitor?.id == monitor && model.isRecording == recording)
    }
}

extension SettingsSharedOwnerTests {
    @Test func teleprompterCleanViewPinSurvivesTheNikonPreferenceRoundTrip() throws {
        let domain = "teleprompter-clean-pin-" + UUID().uuidString
        let storage = try #require(UserDefaults(suiteName: domain))
        defer { storage.removePersistentDomain(forName: domain) }
        let reader = MonitorTeleprompterModel(
            defaults: storage, keyPrefix: "test.",
            scriptFile: URL.temporaryDirectory.appendingPathComponent(domain)
        ) { _ in throw CancellationError() }
        let state = NikonAssistState.restore(storage: storage, teleprompter: reader)
        state.teleprompterEnabled = true
        state.toggleCleanViewPin(.teleprompter)
        state.persist()
        let restored = NikonAssistState.restore(storage: storage, teleprompter: reader)
        #expect(restored.teleprompterEnabled)
        #expect(restored.cleanViewPinnedTools.contains(.teleprompter))
        let withoutReader = NikonAssistState.restore(storage: storage)
        #expect(!withoutReader.cleanViewPinnedTools.contains(.teleprompter))
    }
}
