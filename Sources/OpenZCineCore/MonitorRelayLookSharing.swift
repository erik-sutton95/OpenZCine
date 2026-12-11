import Foundation
import OpenCineMedia
import OpenCineRelay

/// The LUT a relay viewer renders, and whether the operator should hear that Follow Host could
/// not be honoured by this host.
public struct MonitorRelayViewerLUT: Equatable, Sendable {
    public let selection: LUTSelection?
    public let hostLookUnavailable: Bool

    public init(selection: LUTSelection?, hostLookUnavailable: Bool) {
        self.selection = selection
        self.hostLookUnavailable = hostLookUnavailable
    }
}

/// How OpenZCine shares a monitoring look over the relay (wire revision 1): what a host sends
/// for its LUT, and what a viewer renders from it. Both shells call these, so an iPhone and an
/// Android viewer of one host show the same picture.
public enum MonitorRelayLookSharing {
    /// The look a host shares: `active` is its rendered LUT (nil when the LUT tool is off) and
    /// `cube` the cube it renders, sent so a viewer without that look can still show it.
    public static func hostLook(active: LUTSelection?, cube: CubeLUT?) -> MonitorRelayLook {
        guard let active else { return .off }
        switch active {
        case .builtIn(let look):
            return MonitorRelayLook(builtInID: look.rawValue, name: look.rawValue, cube: cube)
        case .stored(_, let fileName):
            return MonitorRelayLook(builtInID: nil, name: displayName(fileName), cube: cube)
        case .sharedByHost(let name, _):
            return MonitorRelayLook(builtInID: nil, name: name, cube: cube)
        }
    }

    /// The built-in look this build has for the host's look, matched by its identifier.
    public static func builtIn(of look: MonitorRelayLook) -> MonitorLUT? {
        look.builtInID.flatMap(MonitorLUT.init(rawValue:))
    }

    /// Whether this viewer can render the host's look: off, a built-in it knows, or a cube.
    public static func isUsable(_ look: MonitorRelayLook) -> Bool {
        look.isOff || builtIn(of: look) != nil || look.cube != nil
    }

    /// The LUT a viewer renders. `own` is this device's own active LUT (its LUT tool and pick);
    /// `hostCubeGeneration` names the host's cube in ``HostSharedLUTStore``.
    public static func viewerLUT(
        choice: RelayViewerLookChoice, hostRevision: Int?, hostLook: MonitorRelayLook?,
        hostCubeGeneration: Int, own: LUTSelection?
    ) -> MonitorRelayViewerLUT {
        let availability = RelayViewerLookPolicy.availability(
            hostRevision: hostRevision, requiredRevision: MonitorRelayProtocol.lookRevision,
            hasLook: hostLook != nil, lookIsUsable: hostLook.map(isUsable) ?? false)
        let decision = RelayViewerLookPolicy.decide(choice: choice, host: availability)
        switch decision.source {
        case .none:
            return .init(selection: nil, hostLookUnavailable: false)
        case .own:
            return .init(selection: own, hostLookUnavailable: decision.hostLookUnavailable)
        case .host:
            guard let hostLook, let name = hostLook.name else {
                return .init(selection: nil, hostLookUnavailable: false)
            }
            if let look = builtIn(of: hostLook) {
                return .init(selection: .builtIn(look), hostLookUnavailable: false)
            }
            return .init(
                selection: .sharedByHost(name: name, generation: hostCubeGeneration),
                hostLookUnavailable: false)
        }
    }

    private static func displayName(_ fileName: String) -> String {
        guard let dot = fileName.lastIndex(of: "."), dot != fileName.startIndex else {
            return fileName
        }
        return String(fileName[..<dot])
    }
}

/// The cube of the look a relay host shared, for render threads resolving
/// ``LUTSelection/sharedByHost(name:generation:)``. Each adoption is a new generation, so a
/// renderer holding an older selection never draws a newer cube under its key.
public final class HostSharedLUTStore: @unchecked Sendable {
    public static let shared = HostSharedLUTStore()
    private let lock = NSLock()
    private var generation = 0
    private var current: CubeLUT?

    public init() {}

    /// Holds `cube` (nil clears) and returns its generation.
    @discardableResult public func adopt(_ cube: CubeLUT?) -> Int {
        lock.lock()
        defer { lock.unlock() }
        generation += 1
        current = cube
        return generation
    }

    /// The held cube when `generation` is still the current one.
    public func cube(generation: Int) -> CubeLUT? {
        lock.lock()
        defer { lock.unlock() }
        return generation == self.generation ? current : nil
    }
}

extension RelayViewerLookChoice {
    /// The operator-facing name the shells' Look setting shows.
    public var operatorLabel: String {
        switch self {
        case .followHost: "Follow Host"
        case .off: "Off"
        case .own: "This Device"
        }
    }

    public init?(operatorLabel: String) {
        guard let choice = Self.allCases.first(where: { $0.operatorLabel == operatorLabel }) else {
            return nil
        }
        self = choice
    }
}
