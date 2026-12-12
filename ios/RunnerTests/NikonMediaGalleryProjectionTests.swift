import Foundation
import OpenZCineCore
import XCTest

@testable import Runner

/// SIMULATED actual gallery callers; no PTP or physical qualification.
@MainActor final class NikonMediaGalleryProjectionTests: XCTestCase {
    private func clip(
        _ name: String, width: UInt32 = 6048, handle: UInt32 = 1,
        date: String = "20260727T120000", stars: Int? = nil
    ) -> MediaClip {
        .init(
            cameraID: "cam", filename: name, handle: handle, storageID: 11,
            sizeBytes: 2, captureDate: date, pixelWidth: width, pixelHeight: 4000, starRating: stars
        )
    }
    private func model(_ clips: [MediaClip]) -> NativeAppModel {
        let model = NativeAppModel()
        model.connection = .connected
        model.mediaClips = clips
        return model
    }
    /// OPENZCINE-IOS-6/-7 (build 281): the catalog screen builds every cell on each render, and a
    /// cell's RAW+J lookup rebuilt the library-wide pairing policy from all clips (246 s main-thread
    /// hang in String.lowercased under a lazy grid). One render's cells must read that render's
    /// projection pass, so a large card stays responsive.
    func testEveryGalleryCellOfALargeLibraryReadsTheRenderProjection() {
        var clips: [MediaClip] = []
        for index in 0..<1_500 {
            let stem = String(format: "DSC_%04d", index)
            clips.append(clip("\(stem).JPG", handle: UInt32(index * 2 + 1)))
            if index.isMultiple(of: 3) {
                clips.append(clip("\(stem).NEF", handle: UInt32(index * 2 + 2)))
            }
        }
        let model = model(clips)
        let projection = model.mediaGalleryProjection
        let started = ContinuousClock.now
        let items = clips.map {
            model.mediaCellItem(
                $0, list: true, selecting: false, duration: nil, projection: projection)
        }
        let elapsed = ContinuousClock.now - started
        XCTAssertLessThan(elapsed, .seconds(2), "\(elapsed) to build \(clips.count) cells")
        XCTAssertTrue(items[0].metadata.contains("RAW+J"), items[0].metadata)
        XCTAssertFalse(items[2].metadata.contains("RAW+J"), items[2].metadata)
        let paired = zip(clips, items).filter { $0.1.metadata.contains("RAW+J") }.map(\.0.filename)
        XCTAssertEqual(paired.count, 500)
        XCTAssertTrue(paired.allSatisfy { $0.hasSuffix(".JPG") })
        XCTAssertEqual(model.rawSibling(of: clips[0])?.filename, "DSC_0000.NEF")
    }
    /// #440: N-RAW and R3D masters without a proxy list in Videos; Show RAW Video also lists the
    /// master behind its proxy, and the projection memo follows the switch.
    func testVideosListUnpairedRawMastersAndShowRawVideoAddsPairedOnes() {
        let saved = PreferencesStore.showRawVideo
        defer { PreferencesStore.showRawVideo = saved }
        let model = model([
            clip("A001.NEV", handle: 1), clip("A002.NEV", handle: 2), clip("A002.MP4", handle: 3),
            clip("A003.R3D", handle: 4), clip("A004.JPG", handle: 5),
        ])
        model.showRawVideo = false
        model.mediaCategoryTab = .videos
        XCTAssertEqual(
            Set(model.filteredMediaClips.map(\.filename)), ["A001.NEV", "A002.MP4", "A003.R3D"])
        model.showRawVideo = true
        XCTAssertEqual(
            Set(model.filteredMediaClips.map(\.filename)),
            ["A001.NEV", "A002.NEV", "A002.MP4", "A003.R3D"])
        XCTAssertTrue(PreferencesStore.showRawVideo)
    }
    private func localDate(_ hour: Int, _ minute: Int, _ second: Int) -> Date {
        Calendar.current.date(
            from: DateComponents(
                year: 2026, month: 12, day: 11, hour: hour, minute: minute, second: second))!
    }
    /// #439: the session row scopes the gallery to the captures made since the camera's session
    /// began, counts as a filter, and Clear returns to all media.
    func testSessionScopeKeepsCapturesSinceTheSessionStartedAndClearRestoresAllMedia() {
        let model = model([
            clip("MORNING.JPG", handle: 1, date: "20261211T090000"),
            clip("TETHER.JPG", handle: 2, date: "20261211T143300"),
        ])
        model.mediaCategoryTab = .photos
        model.mediaTetherReview.begin(bucket: model.mediaBucketID, at: localDate(14, 32, 10))
        let session = model.mediaGalleryPresentation(model.mediaGalleryProjection).filters.session
        XCTAssertEqual(session?.choices.map(\.label), ["SESSION 11 DEC 14:32", "ALL MEDIA"])
        XCTAssertEqual(session?.scope, "all")
        model.applyMediaGalleryFilter(.sessionScope("session"))
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["TETHER.JPG"])
        XCTAssertEqual(model.mediaActiveFilterCount, 1)
        // A reconnect keeps the session; only Start new session moves it.
        model.mediaTetherReview.begin(bucket: model.mediaBucketID, at: localDate(15, 0, 0))
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["TETHER.JPG"])
        model.applyMediaGalleryFilter(.reset)
        XCTAssertEqual(model.filteredMediaClips.count, 2)
        XCTAssertEqual(model.mediaActiveFilterCount, 0)
    }
    /// #439: Follow Latest opens the capture a completed listing adds, never one the card already
    /// held when it was switched on.
    func testFollowLatestOpensOnlyTheCaptureAListingAdds() {
        let model = model([clip("A.JPG", handle: 1, date: "20261211T120000")])
        model.mediaCategoryTab = .photos
        model.mediaTetherReview.begin(bucket: model.mediaBucketID, at: localDate(11, 0, 0))
        XCTAssertNil(model.takeFollowLatestArrival())
        model.applyMediaGalleryFilter(.followLatest)
        XCTAssertNil(model.takeFollowLatestArrival())
        model.mediaClips.append(clip("B.NEF", handle: 3, date: "20261211T120500"))
        model.mediaClips.append(clip("B.JPG", handle: 2, date: "20261211T120500"))
        // The RAW+JPEG pair shows its JPEG, so that is what opens.
        XCTAssertEqual(model.takeFollowLatestArrival()?.filename, "B.JPG")
        XCTAssertNil(model.takeFollowLatestArrival())
        XCTAssertTrue(
            model.mediaGalleryPresentation(model.mediaGalleryProjection).status.hasPrefix(
                "Following latest"))
    }
    /// #461: SHAPE reads the learned orientation, RATING keeps rated shots, and Clear resets both.
    func testShapeAndRatingFiltersComposeWithTheCaptureDay() throws {
        var portrait = clip("PORTRAIT.JPG", handle: 2, date: "20261211T090001", stars: 4)
        portrait.exifOrientation = 6
        let model = model([
            clip("WIDE.JPG", handle: 1, date: "20261211T090000", stars: 2),
            portrait,
            clip("OLD.JPG", handle: 3, date: "20261209T090000", stars: 5),
        ])
        model.mediaCategoryTab = .photos
        let filters = model.mediaGalleryPresentation(model.mediaGalleryProjection).filters
        XCTAssertEqual(filters.shapes.map(\.id), ["WIDE", "TALL"])
        XCTAssertEqual(filters.ratings.map(\.label), ["3+", "4+", "5+"])
        XCTAssertEqual(filters.dateWindows.map(\.id), ["20261211", "20261209"])
        model.applyMediaGalleryFilter(.shape("WIDE"))
        XCTAssertEqual(Set(model.filteredMediaClips.map(\.filename)), ["WIDE.JPG", "OLD.JPG"])
        model.applyMediaGalleryFilter(.rating("3"))
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["OLD.JPG"])
        model.applyMediaGalleryFilter(.shape("WIDE"))
        model.applyMediaGalleryFilter(.rating("4"))
        XCTAssertEqual(model.mediaMinimumRating, 4)
        model.applyMediaGalleryFilter(.dateWindow("20261211"))
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["PORTRAIT.JPG"])
        XCTAssertEqual(model.mediaActiveFilterCount, 2)
        model.applyMediaGalleryFilter(.reset)
        XCTAssertEqual(model.filteredMediaClips.count, 3)
        XCTAssertNil(model.mediaMinimumRating)
        XCTAssertTrue(model.mediaShapeFilters.isEmpty)
    }
    func testActualPhotoRankUsesWholeCategoryBeforeFormatAndKeepsUnknownFourWidthDomain() {
        let model = model([
            clip("L.JPG", width: 6048), clip("M.NEF", width: 4032), clip("S.TIF", width: 3024),
        ])
        model.mediaCategoryTab = .photos
        model.mediaFormatFilters = [.nef]
        model.mediaPhotoSizeFilters = [.medium]
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["M.NEF"])
        model.mediaClips.append(clip("DX.JPG", width: 2000))
        XCTAssertTrue(model.mediaFilterOptions.photoSizes.isEmpty)
        XCTAssertTrue(model.filteredMediaClips.isEmpty)
    }
    func testActualHiddenResolutionChipStillFiltersStillsWithoutOfferingVideoChip() {
        let model = model([clip("L.JPG", width: 6048), clip("M.TIF", width: 4032)])
        model.mediaCategoryTab = .photos
        model.mediaResolutionFilters = [.sixK]
        XCTAssertTrue(model.mediaFilterOptions.resolutions.isEmpty)
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["L.JPG"])
    }
    func testActualBackupMembershipMatchesEitherCardAndRawPairIsSurvivorQualified() {
        var jpeg = clip("A.JPG")
        jpeg.storageLocations = [.init(storageID: 11, handle: 1), .init(storageID: 22, handle: 2)]
        let raw = clip("A.NEF", handle: 3)
        let model = model([jpeg, raw])
        model.mediaCategoryTab = .photos
        model.mediaStorageSlotFilter = 22
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["A.JPG"])
        model.mediaStorageSlotFilter = nil
        model.mediaFormatFilters = [.nef]
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["A.NEF"])
        XCTAssertEqual(model.rawSibling(of: jpeg)?.filename, "A.NEF")
    }
    func testActualOfflineRawSurvivesUncachedJPEGAndDoesNotReadCacheWhileConnected() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = MediaClipStore(root: root)
        let raw = clip("A.NEF", handle: 2)
        let url = try store.localURL(cameraID: raw.cameraID, filename: raw.filename)
        try FileManager.default.createDirectory(
            at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data([1, 2]).write(to: url)
        let model = NativeAppModel(mediaClipStore: store)
        model.mediaCategoryTab = .photos
        model.mediaClips = [clip("A.JPG"), raw]
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["A.NEF"])
        model.connection = .connected
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["A.JPG"])
    }
    func testActualBurstRepresentativeSortAndExpandedOrderUseOneGridPass() {
        let a = clip("DSC_0001.JPG", handle: 1)
        let b = clip("DSC_0002.JPG", handle: 2, date: "20260727T120001")
        let c = clip("DSC_0003.JPG", handle: 3, date: "20260727T120002")
        let later = clip("LATER.JPG", handle: 4, date: "20260727T120020")
        let model = model([c, later, a, b])
        model.mediaCategoryTab = .photos
        model.mediaSortOrder = .newest
        XCTAssertEqual(model.burstExpanded([a, b, a]), [a, b])
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["LATER.JPG", "DSC_0001.JPG"])
        XCTAssertEqual(
            model.burstMembers(of: a).map(\.filename),
            ["DSC_0001.JPG", "DSC_0002.JPG", "DSC_0003.JPG"])
        XCTAssertEqual(
            model.burstExpanded([a, b, a]).map(\.filename),
            ["DSC_0001.JPG", "DSC_0002.JPG", "DSC_0003.JPG"])
        let late = clip("NOT_IN_PASS.JPG", handle: 5, date: "20260727T120040")
        XCTAssertEqual(model.burstExpanded([a, late, late]), [a, b, c, late])
        var updated = b
        updated.starRating = 4
        model.mediaClips = [a, updated, c]
        XCTAssertEqual(model.burstExpanded([a]), [a, updated, c])
        model.mediaClips = []
        XCTAssertEqual(model.burstExpanded([a, late, a]), [a, late])
    }
    func testActualRatingPayloadUpdateRebuildsPolicyAndPreservesNumericAndFilenameTies() {
        var a = clip("A.JPG", stars: 0)
        var b = clip("B.JPG", stars: 5)
        var c = clip("C.JPG", stars: 2)
        a.storageID = nil
        b.storageID = nil
        c.storageID = nil
        let model = model([a, b, c])
        model.mediaCategoryTab = .photos
        model.mediaSortOrder = .rating
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["B.JPG", "C.JPG", "A.JPG"])
        a.starRating = 5
        model.mediaClips = [a, b, c]
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["B.JPG", "A.JPG", "C.JPG"])
        model.mediaCategoryTab = .favorites
        model.mediaClips = [clip("D.JPG"), a]
        // #430: Favourites read the heart alone, as on Android; stars do not add a clip.
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), [])
        a.isFavorite = true
        model.mediaClips = [clip("D.JPG"), a]
        XCTAssertEqual(model.filteredMediaClips.map(\.filename), ["A.JPG"])
    }
}
