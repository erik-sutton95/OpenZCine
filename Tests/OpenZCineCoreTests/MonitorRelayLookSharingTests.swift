import Foundation
import OpenCineMedia
import OpenCineRelay
import Testing

@testable import OpenZCineCore

@Suite struct MonitorRelayLookSharingTests {
    @Test func deployedProfileStepsToRevisionOneAndReadsTheLookKind() throws {
        let profile = DeployedMonitorRelayCodec().profile
        #expect(profile.version == 2 && profile.revision == 1)
        #expect(profile.isExtensionKind(MonitorRelayProtocol.Kind.look.rawValue))
        let wire = MonitorRelayFraming.encode(kind: .look, payload: MonitorRelayLook.off.encoded())
        let decoded = try #require(try MonitorRelayFraming.decode(from: wire))
        #expect(decoded.kind == .look)
        #expect(try MonitorRelayLook.decode(decoded.payload) == .off)
    }

    @Test func hostSharesItsActiveLookOrOff() {
        #expect(MonitorRelayLookSharing.hostLook(active: nil, cube: nil) == .off)
        let cube = MonitorLUT.monochrome.cube(size: 2)
        let builtIn = MonitorRelayLookSharing.hostLook(active: .builtIn(.monochrome), cube: cube)
        #expect(builtIn.builtInID == "Mono" && builtIn.name == "Mono" && builtIn.cube == cube)
        let stored = MonitorRelayLookSharing.hostLook(
            active: .stored(category: .custom, fileName: "Show LUT.cube"), cube: cube)
        #expect(stored.builtInID == nil && stored.name == "Show LUT" && stored.cube == cube)
    }

    @Test func viewerRecognisesBuiltInsAndKnowsWhichLooksItCanRender() {
        let known = MonitorRelayLook(builtInID: "N-Log→709", name: "N-Log→709", cube: nil)
        #expect(MonitorRelayLookSharing.builtIn(of: known) == .nLogRec709)
        #expect(MonitorRelayLookSharing.isUsable(known))
        let future = MonitorRelayLook(builtInID: "Future Look", name: "Future Look", cube: nil)
        #expect(MonitorRelayLookSharing.builtIn(of: future) == nil)
        #expect(!MonitorRelayLookSharing.isUsable(future))
        let futureWithCube = MonitorRelayLook(
            builtInID: "Future Look", name: "Future Look", cube: MonitorLUT.monochrome.cube(size: 2)
        )
        #expect(MonitorRelayLookSharing.isUsable(futureWithCube))
        #expect(MonitorRelayLookSharing.isUsable(.off))
    }

    @Test func followHostRendersTheHostsLookAndKeepsOwnUntilItArrives() {
        let own = LUTSelection.builtIn(.log3G10Rec709)
        func resolve(
            _ choice: RelayViewerLookChoice = .followHost, revision: Int? = 1,
            look: MonitorRelayLook? = nil, own: LUTSelection? = own
        ) -> MonitorRelayViewerLUT {
            MonitorRelayLookSharing.viewerLUT(
                choice: choice, hostRevision: revision, hostLook: look, hostCubeGeneration: 7,
                own: own)
        }
        #expect(resolve().selection == own && !resolve().hostLookUnavailable)
        let mono = MonitorRelayLook(builtInID: "Mono", name: "Mono", cube: nil)
        #expect(resolve(look: mono).selection == .builtIn(.monochrome))
        #expect(resolve(look: .off).selection == nil)
        let custom = MonitorRelayLook(
            builtInID: nil, name: "Show LUT", cube: MonitorLUT.monochrome.cube(size: 2))
        #expect(
            resolve(look: custom).selection == .sharedByHost(name: "Show LUT", generation: 7))
        let older = resolve(revision: 0, look: nil)
        #expect(older.selection == own && older.hostLookUnavailable)
        let unusable = resolve(look: MonitorRelayLook(builtInID: "X", name: "X", cube: nil))
        #expect(unusable.selection == own && unusable.hostLookUnavailable)
        #expect(resolve(.off, look: mono).selection == nil)
        #expect(resolve(.own, look: mono).selection == own)
        #expect(resolve(.own, look: mono, own: nil).selection == nil)
    }

    @Test func sharedHostCubeIsServedOnlyForItsGeneration() {
        let store = HostSharedLUTStore()
        let cube = MonitorLUT.monochrome.cube(size: 2)
        let first = store.adopt(cube)
        #expect(store.cube(generation: first) == cube)
        let second = store.adopt(MonitorLUT.nLogRec709.cube(size: 2))
        #expect(second != first && store.cube(generation: first) == nil)
        #expect(store.cube(generation: second) != nil)
    }

    @Test func sharedByHostSelectionHasItsOwnCacheKeyAndNeverPersists() throws {
        let selection = LUTSelection.sharedByHost(name: "Show LUT", generation: 3)
        #expect(selection.cacheKey == "sharedByHost:3")
        let decoded = try JSONDecoder().decode(
            LUTSelection.self, from: JSONEncoder().encode(selection))
        #expect(decoded == .builtIn(.log3G10Rec709))
    }

    @Test func lookChoiceLabelsNameEveryCase() {
        #expect(
            RelayViewerLookChoice.allCases.map(\.operatorLabel) == [
                "Follow Host", "Off", "This Device",
            ])
        #expect(RelayViewerLookChoice(operatorLabel: "This Device") == .own)
    }
}
