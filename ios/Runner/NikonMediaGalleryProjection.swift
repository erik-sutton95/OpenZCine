import Foundation
import OpenCineCameraControls
import OpenCineCore
import OpenCineMedia
import OpenCineNikon
import OpenZCineCore

/// Captured data mapping only. Projection/filter/sort/expansion loops belong to the neutral owner.
struct NikonAppGalleryProjection {
    let result: MonitorMediaProjectionResult
    let policy: NikonAppleGalleryProjectionPolicy
    private let rowsByID: [MediaAssetID: MediaClip]
    private let idsByLegacy: [String: MediaAssetID]
    private let ids: [MediaAssetID]
    private let request: MonitorMediaProjectionRequest
    init(
        clips: [MediaClip], actualIDs: [String: MediaAssetID], category: MediaCategoryTab,
        sort: MediaSortOrder, formats: Set<MediaFormatChip>,
        resolutions: Set<NikonMediaResolutionBucket>,
        photoSizes: Set<NikonMediaPhotoSizeClass>, captureDay: String?,
        storage: UInt32?,
        requireLocal: Bool, downloaded: (MediaClip) -> Bool, showsRawVideo: Bool = false,
        capturedSince: String? = nil, shapes: Set<MonitorMediaShape> = [],
        minimumRating: Int? = nil,
        now: Date = Date(), calendar: Calendar = .current
    ) {
        MediaPerformanceProbe.count(.projectionPass)
        let input = clips.map {
            Self.input(
                $0, actualID: actualIDs[$0.id],
                localEligible: requireLocal ? downloaded($0) : nil)
        }
        policy = .init(items: input, now: now, calendar: calendar, showsRawVideo: showsRawVideo)
        rowsByID = Dictionary(zip(input.map(\.id), clips), uniquingKeysWith: { first, _ in first })
        idsByLegacy = Dictionary(
            input.map { ($0.legacyID, $0.id) }, uniquingKeysWith: { first, _ in first })
        ids = input.map(\.id)
        request = .init(
            category: Self.category(category), sort: Self.sort(sort),
            formats: Set(formats.map(\.rawValue)),
            resolutions: Set(resolutions.map(\.rawValue)),
            photoSizes: Set(photoSizes.map(\.rawValue)), dateWindow: captureDay,
            storage: storage.map(String.init), requireLocal: requireLocal,
            capturedSince: capturedSince, shapes: Set(shapes.map(\.rawValue)),
            minimumRating: minimumRating)
        result = MonitorMediaProjection.project(ids, request: request, policy: policy)
    }
    var gridClips: [MediaClip] { result.gridIDs.compactMap { rowsByID[$0] } }
    /// The whole listing as Follow Latest reads it, in this pass's identities.
    var followListing: [MonitorMediaFollowLatest.Entry] {
        ids.map { id in
            .init(
                id: id,
                captureStamp: rowsByID[id].flatMap {
                    MonitorMediaCaptureStamp.normalized($0.captureDate)
                })
        }
    }
    /// The listed clip behind one of this pass's identities.
    func clip(_ id: MediaAssetID) -> MediaClip? { rowsByID[id] }
    private var categoryCounts: [MediaCategoryTab: Int] = [:]
    /// Projects every category once, so the navigation counts read stored values.
    mutating func precomputeCategoryCounts() {
        var counts: [MediaCategoryTab: Int] = [:]
        for category in MediaCategoryTab.allCases { counts[category] = count(in: category) }
        categoryCounts = counts
    }
    /// Grid count of `category` under the same filters (the Media navigation counts).
    func count(in category: MediaCategoryTab) -> Int {
        if let known = categoryCounts[category] { return known }
        let category = Self.category(category)
        guard category != request.category else { return result.gridIDs.count }
        let other = MonitorMediaProjectionRequest(
            category: category, sort: request.sort, formats: request.formats,
            resolutions: request.resolutions, photoSizes: request.photoSizes,
            dateWindow: request.dateWindow, storage: request.storage,
            requireLocal: request.requireLocal, capturedSince: request.capturedSince,
            shapes: request.shapes, minimumRating: request.minimumRating)
        return MonitorMediaProjection.project(ids, request: other, policy: policy).gridIDs.count
    }
    var filterOptions: NikonMediaFilterOptions {
        .init(
            formats: result.offered.formats.compactMap(MediaFormatChip.init(rawValue:)),
            resolutions: result.offered.resolutions.compactMap(
                NikonMediaResolutionBucket.init(rawValue:)),
            photoSizes: result.offered.photoSizes.compactMap(
                NikonMediaPhotoSizeClass.init(rawValue:)),
            dateWindows: [])
    }
    /// DATE choices: one camera capture day (`YYYYMMDD`) each, newest first.
    var captureDays: [String] { result.offered.dateWindows }
    /// SHAPE choices that split the current tab.
    var shapes: [MonitorMediaShape] {
        result.offered.shapes.compactMap(MonitorMediaShape.init(rawValue:))
    }
    /// RATING thresholds that split the current tab.
    var ratings: [Int] { result.offered.ratings }
    func series(for clip: MediaClip) -> BurstSeries? {
        guard let id = idsByLegacy[clip.id], let group = result.group(for: id) else { return nil }
        return .init(memberIDs: group.members.compactMap { rowsByID[$0]?.id })
    }
    func members(of clip: MediaClip, current: [MediaClip]) -> [MediaClip] {
        guard let id = idsByLegacy[clip.id], let group = result.group(for: id) else { return [] }
        let byLegacy = Dictionary(
            current.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        return group.members.compactMap { rowsByID[$0]?.id }.compactMap { byLegacy[$0] }
    }
    func expanded(_ clips: [MediaClip], current: [MediaClip]) -> [MediaClip] {
        let byLegacy = Dictionary(
            current.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let supplied = Dictionary(
            clips.map { (idsByLegacy[$0.id] ?? Self.sourceID($0), $0) },
            uniquingKeysWith: { first, _ in first })
        let available = Set(rowsByID.compactMap { byLegacy[$0.value.id] == nil ? nil : $0.key })
        return result.expansion(
            clips.map { idsByLegacy[$0.id] ?? Self.sourceID($0) },
            availableMemberIDs: available
        ).compactMap { entry in
            switch entry {
            case .supplied(let id): supplied[id]
            case .member(let id): rowsByID[id].flatMap { byLegacy[$0.id] }
            }
        }
    }
    static func ungroupedExpanded(_ clips: [MediaClip]) -> [MediaClip] {
        Self(
            clips: [], actualIDs: [:], category: .all, sort: .newest,
            formats: [], resolutions: [], photoSizes: [], captureDay: nil, storage: nil,
            requireLocal: false, downloaded: { _ in false }
        ).expanded(clips, current: [])
    }
    func rawSibling(of clip: MediaClip) -> MediaClip? {
        guard let id = idsByLegacy[clip.id], let sibling = policy.rawCompanion(of: id) else {
            return nil
        }
        return rowsByID[sibling]
    }
    static func sorted(_ clips: [MediaClip], order: MediaSortOrder) -> [MediaClip] {
        // Preserve duplicates accepted by the legacy sort API; only the source comparator moves.
        clips.sorted {
            NikonAppleGalleryProjectionPolicy.compare(
                input($0), input($1),
                sort: sort(order)) == .orderedAscending
        }
    }
    static func rawSibling(of clip: MediaClip, in clips: [MediaClip]) -> MediaClip? {
        let items = clips.map { input($0) }
        let policy = NikonAppleGalleryProjectionPolicy(
            items: items, now: Date(), calendar: .current)
        guard let sibling = policy.rawCompanion(of: sourceID(clip)) else { return nil }
        return zip(items, clips).first { $0.0.id == sibling }?.1
    }
    /// `rawSibling(of:in:)` for every clip of `clips` over one policy: the ids that have one.
    static func rawPairedIDs(_ clips: [MediaClip], in all: [MediaClip]) -> Set<String> {
        let items = all.map { input($0) }
        let known = Set(items.map(\.id))
        let policy = NikonAppleGalleryProjectionPolicy(
            items: items, now: Date(), calendar: .current)
        return Set(
            clips.filter { policy.rawCompanion(of: sourceID($0)).map(known.contains) ?? false }
                .map(\.id))
    }
    private static func input(
        _ clip: MediaClip, actualID: MediaAssetID? = nil,
        localEligible: Bool? = nil
    ) -> NikonGallerySourceItem {
        var memberships = Set(clip.allLocations.map(\.storageID))
        if let primary = clip.storageID { memberships.insert(primary) }
        return .init(
            id: actualID ?? sourceID(clip), legacyID: clip.id, namespace: clip.cameraID,
            filename: clip.filename, captureDate: clip.captureDate, pixelWidth: clip.pixelWidth,
            pixelHeight: clip.pixelHeight, sourcePixelWidth: clip.sourcePixelWidth,
            storageID: clip.storageID, storageMembership: memberships.isEmpty ? nil : memberships,
            handle: clip.handle, favorite: clip.isFavorite, rating: clip.starRating,
            localEligible: localEligible, exifOrientation: clip.exifOrientation)
    }
    static func sourceID(_ clip: MediaClip) -> MediaAssetID {
        NikonMediaLibraryAssets.asset(
            namespace: clip.cameraID, identity: clip.id,
            filename: clip.filename, captureDate: clip.captureDate, sizeBytes: clip.sizeBytes,
            pixelWidth: clip.pixelWidth, pixelHeight: clip.pixelHeight
        ).id
    }
    private static func category(_ value: MediaCategoryTab) -> MonitorMediaProjectionCategory {
        switch value {
        case .all: .all
        case .videos: .videos
        case .photos: .photos
        case .favorites: .favorites
        }
    }
    private static func sort(_ value: MediaSortOrder) -> MonitorMediaProjectionSort {
        switch value {
        case .newest: .newest
        case .oldest: .oldest
        case .name: .name
        case .rating: .rating
        }
    }
}

extension NativeAppModel {
    var mediaProjectionPass: NikonAppGalleryProjection {
        let actualIDs = Dictionary(
            (mediaLibrary?.records ?? []).map { ($0.payload.id, $0.asset.id) },
            uniquingKeysWith: { first, _ in first })
        return .init(
            clips: mediaClips, actualIDs: actualIDs, category: mediaCategoryTab,
            sort: mediaSortOrder, formats: mediaFormatFilters, resolutions: mediaResolutionFilters,
            photoSizes: mediaPhotoSizeFilters, captureDay: mediaCaptureDay,
            storage: mediaStorageSlotFilter,
            requireLocal: !isConnected, downloaded: isClipDownloaded, showsRawVideo: showRawVideo,
            capturedSince: mediaSessionCapturedSince, shapes: mediaShapeFilters,
            minimumRating: mediaMinimumRating)
    }

    /// The tether session of the camera this browser lists, when it has one (#439).
    var mediaTetherSession: MonitorMediaTetherSession? {
        mediaBrowserSource == .camera ? mediaTetherReview.session(for: mediaBucketID) : nil
    }

    /// The session scope's lower bound while the operator scopes the gallery to it.
    var mediaSessionCapturedSince: String? {
        mediaTetherReview.scopesToSession ? mediaTetherSession?.capturedSince : nil
    }

    /// Follow Latest (#439): the capture a completed camera listing just added, to open. Learns
    /// every completed listing, so a later switch-on never reopens what the card already held.
    func takeFollowLatestArrival() -> MediaClip? {
        guard mediaBrowserSource == .camera, isConnected, !mediaFetchInProgress else { return nil }
        let pass = mediaGalleryProjection
        guard
            let id = mediaTetherReview.observe(
                bucket: mediaBucketID, listing: pass.followListing, in: pass.result)
        else { return nil }
        return pass.clip(id)
    }

    /// Supplies current source metadata to the shared gallery and its typed filter form.
    func mediaGalleryPresentation(_ pass: NikonAppGalleryProjection)
        -> MonitorMediaGalleryPresentation
    {
        let options = pass.filterOptions
        let year = Calendar.current.component(.year, from: Date())
        let slots = mediaBrowserSource == .camera ? mediaStorageSlots : []
        let session = mediaTetherSession
        // Looked up before the presentation so its one expression type-checks in time.
        let following =
            session != nil && mediaTetherReview.follow.isOn ? localized("Following latest · ") : ""
        let progress: String
        if mediaFetchInProgress {
            progress =
                mediaFetchListedCount == 0
                ? localized("Scanning…")
                : localized("Listing… \(String(mediaFetchListedCount)) found")
        } else {
            progress =
                isConnected && mediaBrowserSource == .camera
                ? localized("Camera + local cache") : localized("Available on this phone")
        }
        let status = following + progress
        return .init(
            projection: pass.result,
            categories: MediaCategoryTab.allCases.map {
                .init(id: $0.id, title: $0.rawValue, count: pass.count(in: $0))
            },
            category: mediaCategoryTab.id, layout: mediaBrowserLayout,
            thumbnailSize: mediaThumbnailSize, sortTitle: mediaSortOrder.rawValue.capitalized,
            status: status,
            activeFilterCount: mediaActiveFilterCount,
            filters: .init(
                formats: options.formats.map(\.rawValue),
                resolutions: options.resolutions.map(\.rawValue),
                photoSizes: options.photoSizes.map { .init(id: $0.rawValue, label: $0.rawValue) },
                dateWindows: pass.captureDays.map {
                    .init(id: $0, label: MonitorMediaCaptureStamp.dayLabel($0, currentYear: year))
                },
                storage: slots.map {
                    .init(id: String($0.storageID), label: mediaSlotChipLabel($0.slotNumber))
                },
                formatSelection: Set(mediaFormatFilters.map(\.rawValue)),
                resolutionSelection: Set(mediaResolutionFilters.map(\.rawValue)),
                photoSizeSelection: Set(mediaPhotoSizeFilters.map(\.rawValue)),
                dateWindow: mediaCaptureDay,
                storageID: mediaStorageSlotFilter.map(String.init),
                session: session.map { session in
                    .init(
                        choices: session.scopeChoices.map { .init(id: $0.id, label: $0.label) },
                        scope: mediaTetherReview.scopesToSession
                            ? MonitorMediaTetherSession.sessionScopeID
                            : MonitorMediaTetherSession.allScopeID,
                        followsLatest: mediaTetherReview.follow.isOn)
                },
                shapes: pass.shapes.map { .init(id: $0.rawValue, label: $0.rawValue) },
                shapeSelection: Set(mediaShapeFilters.map(\.rawValue)),
                ratings: pass.ratings.map {
                    .init(id: String($0), label: MonitorMediaRatingThreshold.label($0))
                },
                minimumRating: mediaMinimumRating.map(String.init)),
            storage: slots.map {
                .init(
                    id: String($0.storageID), title: mediaSlotTitle($0.slotNumber),
                    summary: $0.summaryLine, selected: mediaStorageSlotFilter == $0.storageID)
            })
    }

    /// Applies a declared source choice; card labels never become storage identities.
    func applyMediaGalleryFilter(_ action: MonitorMediaGalleryFilterAction) {
        switch action {
        case .format(let id):
            if let value = MediaFormatChip(rawValue: id) { toggleMediaFormatFilter(value) }
        case .resolution(let id):
            if let value = NikonMediaResolutionBucket(rawValue: id) {
                toggleMediaResolutionFilter(value)
            }
        case .photoSize(let id):
            if let value = NikonMediaPhotoSizeClass(rawValue: id) {
                toggleMediaPhotoSizeFilter(value)
            }
        case .dateWindow(let id):
            // Only an offered day, or the selected one being cleared, is a capture day.
            guard id == mediaCaptureDay || mediaGalleryProjection.captureDays.contains(id)
            else { return }
            toggleMediaCaptureDay(id)
        case .shape(let id):
            if let value = MonitorMediaShape(rawValue: id) { toggleMediaShapeFilter(value) }
        case .rating(let id):
            guard let value = Int(id),
                value == mediaMinimumRating || mediaGalleryProjection.ratings.contains(value)
            else { return }
            toggleMediaMinimumRating(value)
        case .storage(let id):
            guard mediaBrowserSource == .camera, let value = UInt32(id),
                mediaStorageSlots.contains(where: { $0.storageID == value })
            else { return }
            mediaStorageSlotFilter = mediaStorageSlotFilter == value ? nil : value
        case .reset: clearMediaFilters()
        case .sessionScope(let id):
            mediaTetherReview.scopesToSession = id == MonitorMediaTetherSession.sessionScopeID
        case .followLatest: mediaTetherReview.follow.isOn.toggle()
        case .newSession:
            guard mediaBrowserSource == .camera else { return }
            mediaTetherReview.restart(bucket: mediaBucketID, at: Date())
            mediaTetherReview.scopesToSession = true
        }
    }
}

/// Tethered review state the media browser keeps for one app run (#439): one session per camera,
/// begun when the app first connects to it and kept across reconnects, the operator's scope and
/// Follow Latest. Nothing is stored; membership is each capture's card date.
struct MediaTetherReview {
    private var sessions: [String: MonitorMediaTetherSession] = [:]
    /// Whether the gallery shows only the current session's captures.
    var scopesToSession = false
    var follow = MonitorMediaFollowLatest()
    private var followBucket: String?

    /// The session of camera bucket `bucket`, if the app connected to it in this run.
    func session(for bucket: String) -> MonitorMediaTetherSession? { sessions[bucket] }

    /// Begins `bucket`'s session at `date` unless this run already has one (a reconnect keeps it).
    mutating func begin(bucket: String, at date: Date) {
        if sessions[bucket] == nil { sessions[bucket] = .init(started: date) }
    }

    /// Starts a new session for `bucket` at `date`.
    mutating func restart(bucket: String, at date: Date) {
        sessions[bucket] = .init(started: date)
    }

    /// Learns a completed listing of `bucket` and returns the arrival to open, if any. Another
    /// camera's listing starts over, so switching cameras never opens its whole card.
    mutating func observe(
        bucket: String, listing: [MonitorMediaFollowLatest.Entry],
        in result: MonitorMediaProjectionResult
    ) -> MediaAssetID? {
        if followBucket != bucket {
            followBucket = bucket
            follow = MonitorMediaFollowLatest(isOn: follow.isOn)
        }
        return follow.observe(listing: listing, in: result)
    }
}

/// Card slot names, looked up outside the gallery presentation so it type-checks in time.
private func mediaSlotChipLabel(_ number: Int) -> String { localized("SLOT \(String(number))") }

private func mediaSlotTitle(_ number: Int) -> String { localized("Slot \(String(number))") }
