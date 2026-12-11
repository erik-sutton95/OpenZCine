package com.opencapture.openzcine.media

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.opencapture.opencine.appkitnative.MonitorBitmapStillLook
import com.opencapture.opencine.cameracontrols.AssistHost
import com.opencapture.opencine.cameracontrols.MonitorOperatorAssistSource
import com.opencapture.opencine.appkit.*
import com.opencapture.opencine.media.MonitorStillExif
import com.opencapture.opencine.cameracontrols.MonitorOperatorPhotoScreen
import com.opencapture.opencine.nikon.NikonMediaClipRecord
import com.opencapture.opencine.nikon.NikonNative
import com.opencapture.opencine.nikon.NikonStillPhotoClassification
import com.opencapture.opencine.nikon.NikonStillPreviewStrategy
import com.opencapture.openzcine.bridge.SwiftCore
import com.opencapture.openzcine.diagnostics.AndroidDiagnosticEvent
import com.opencapture.openzcine.settings.SettingsPalette
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private const val PROGRESSIVE_DECODE_STEP_BYTES = 256L * 1_024L

/** Native image/record ports composed into the complete shared still-picture owner. */
@Composable
internal fun MediaStillViewer(
    cacheStore: MediaCacheStore,
    library: MonitorMediaLibraryModel<NikonLibraryClip>,
    record: MonitorMediaRecord<NikonLibraryClip>,
    admission: MonitorMediaLibraryActionToken,
    sourceCurrent: () -> Boolean,
    operations: MonitorMediaGalleryOperations<NikonLibraryClip>,
    assist: MonitorAssistState,
    cameraTransferAvailable: Boolean,
    connectionOwner: Long?,
    rawRecord: MonitorMediaRecord<NikonLibraryClip>? = null,
    collection: List<MonitorMediaRecord<NikonLibraryClip>> = emptyList(),
    selectRecord: ((MonitorMediaRecord<NikonLibraryClip>) -> Unit)? = null,
    thumbnail: (@Composable (MonitorMediaPictureRequest<NikonLibraryClip>, Modifier) -> Unit)? = null,
    onRatingMirrored: (NikonMediaClipRecord, Int) -> Unit = { _, _ -> },
    onCaptureRatingCompletion: ((NikonMediaClipRecord) -> NikonMediaRatingCompletion)? = null,
    onRatingDiagnostic: (AndroidDiagnosticEvent) -> Unit = {},
    onResolvedObjectSize: (NikonMediaClipRecord, Long) -> Unit = { _, _ -> },
    onDeleted: (() -> Unit)? = null,
    onDeletedReturning: ((MonitorMediaLibraryActionToken) -> Unit)? = null,
    /** Opens the shared delivery popup for the still, the same entry as clips (A4-18). */
    onShare: ((MonitorMediaRecord<NikonLibraryClip>) -> Unit)? = null,
    /** The gallery's order a sideways swipe pages through, and where it hands the next item. */
    swipeList: List<MonitorMediaRecord<NikonLibraryClip>> = emptyList(),
    swipeTo: ((MonitorMediaRecord<NikonLibraryClip>) -> Unit)? = null,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val io = remember(library, record.asset.id, admission, cacheStore, connectionOwner) {
        NikonStillPictureIO(cacheStore, cameraTransferAvailable, connectionOwner, onResolvedObjectSize)
    }
    val variants = remember(record, rawRecord) {
        if (rawRecord == null) emptyList() else listOf(
            MonitorMediaPictureVariant("JPG", record), MonitorMediaPictureVariant("RAW", rawRecord))
    }
    val rating = MonitorMediaPictureRatingService<NikonLibraryClip>(levels = (1..5).toList(),
        read = { request ->
            if (!cameraTransferAvailable || !SwiftCore.isAvailable || !request.isCurrent()) null
            else {
                val clip = request.record.payload.clip
                val completion = onCaptureRatingCompletion?.invoke(clip)
                val value = withContext(Dispatchers.IO) {
                    val owner = connectionOwner
                    if (owner == null || !request.isCurrent()) -1
                    else NikonNative.sessionObjectRating(owner, clip.handle.toInt())
                }
                if (value < 0 || !request.isCurrent() || completion?.isCurrent == false) null
                else if (completion != null && !completion.mirror(value)) null
                else { if (completion == null) onRatingMirrored(clip, value); value }
            }
        }, commit = { target, request ->
            val clip = request.record.payload.clip
            val completion = onCaptureRatingCompletion?.invoke(clip)
            if (!request.isCurrent() || completion?.isCurrent == false || connectionOwner == null ||
                !cameraTransferAvailable || !SwiftCore.isAvailable) MonitorMediaPictureRatingResult.Unavailable
            else {
                onRatingDiagnostic(AndroidDiagnosticEvent.RATING_WRITE_ATTEMPTED)
                val written = withContext(Dispatchers.IO) {
                    if (!request.isCurrent()) -1 else {
                        val result = NikonNative.sessionSetObjectRating(connectionOwner, clip.handle.toInt(), target)
                        if (result >= 0 && rawRecord != null && request.isCurrent()) {
                            // JPEG remains confirming identity; the paired RAW may refuse independently.
                            NikonNative.sessionSetObjectRating(connectionOwner, rawRecord.payload.clip.handle.toInt(), target)
                        }
                        result
                    }
                }
                if (!request.isCurrent() || completion?.isCurrent == false) MonitorMediaPictureRatingResult.Unavailable
                else when (val outcome = ratingWriteResult(written)) {
                    is RatingWriteResult.Confirmed -> {
                        if (completion != null && !completion.mirror(outcome.stars)) MonitorMediaPictureRatingResult.Unavailable
                        else {
                            if (completion == null) onRatingMirrored(clip, outcome.stars)
                            onRatingDiagnostic(AndroidDiagnosticEvent.RATING_WRITE_CONFIRMED)
                            MonitorMediaPictureRatingResult.Confirmed(outcome.stars)
                        }
                    }
                    is RatingWriteResult.Refused -> {
                        onRatingDiagnostic(if (outcome.code == PTP_ACCESS_DENIED) AndroidDiagnosticEvent.RATING_WRITE_REFUSED_ACCESS_DENIED
                            else AndroidDiagnosticEvent.RATING_WRITE_REFUSED)
                        MonitorMediaPictureRatingResult.Refused(ratingRefusalMessage(outcome.code))
                    }
                }
            }
        })
    val sharing = MonitorMediaPictureSharing<NikonLibraryClip>(readiness = { request ->
        if (io.completed(request) != null && operations.access?.invoke(request.record)?.share != false)
            MonitorMediaPictureShareReadiness.READY else MonitorMediaPictureShareReadiness.UNAVAILABLE
    })
    MonitorOperatorPhotoScreen(library = library, record = record, admission = admission, assist = assist,
        loaders = MonitorMediaPictureLoaders(preview = io::preview, cached = io::cached, progressive = io::progressive),
        operations = operations, sourceCurrent = sourceCurrent, variants = variants, rating = rating, sharing = sharing,
        share = onShare?.let { open -> { request -> if (request.isCurrent()) open(request.record) } }, collection = collection, selectRecord = selectRecord, collectionThumbnail = thumbnail,
        deleted = onDeleted, deletedReturning = onDeletedReturning, close = onClose,
        // The playback page's assist bar: the same tool order store and assist host as clip
        // playback, and the native still look for peaking, false colour and zebra on the photo.
        usageStore = remember(context) { MonitorToolUsagePreferences(
            context.getSharedPreferences("assist", Context.MODE_PRIVATE), "assistToolUsage.v1") },
        assists = remember { MonitorOperatorAssistSource(
            AssistHost(SettingsPalette.peaking, SettingsPalette.highlight, SettingsPalette.midtone), null, {}, null) },
        stillLook = remember { MonitorBitmapStillLook() },
        swipeList = swipeList, swipeTo = swipeTo, exif = io::shootingData)
}

/** Only SDK transfer and native bitmap/EXIF facts live here; the shared owner schedules and joins. */
private class NikonStillPictureIO(
    private val cache: MediaCacheStore,
    private val cameraTransferAvailable: Boolean,
    private val connectionOwner: Long?,
    private val onResolvedObjectSize: (NikonMediaClipRecord, Long) -> Unit,
) {
    private val thumbnails = mutableMapOf<com.opencapture.opencine.media.MediaAssetID, Bitmap?>()
    private val complete = mutableMapOf<com.opencapture.opencine.media.MediaAssetID, MediaCacheEntry>()
    /** The shot's shooting data, read once the whole file is in the cache; while it still streams
     * from the card the read waits for it. */
    suspend fun shootingData(request: MonitorMediaPictureRequest<NikonLibraryClip>): MonitorStillExif? {
        val value = request.record.payload
        while (currentCoroutineContext().isActive && request.isCurrent()) {
            val entry = complete[request.record.asset.id] ?: withContext(Dispatchers.IO) {
                cache.completedEntryOrNull(value.bucket, MediaCacheObjectIdentity(value.clip), value.clip.sizeBytes)
            }
            if (entry != null) {
                val exif = withContext(Dispatchers.IO) { MonitorStillExifReader.read(entry.finalPath.toFile()) }
                return exif.takeIf { request.isCurrent() }
            }
            if (!cameraTransferAvailable) return null
            delay(600)
        }
        return null
    }
    fun completed(request: MonitorMediaPictureRequest<NikonLibraryClip>): MediaCacheEntry? =
        complete[request.record.asset.id]?.takeIf { request.isCurrent() && it.state == MediaCacheState.COMPLETE }
    suspend fun preview(request: MonitorMediaPictureRequest<NikonLibraryClip>): Bitmap? {
        if (!request.isCurrent()) return null
        val value = request.record.payload
        val bitmap = withContext(Dispatchers.IO) {
            if (!cameraTransferAvailable || !SwiftCore.isAvailable || connectionOwner == null || !request.isCurrent()) null
            else NikonNative.sessionUprightThumbnail(connectionOwner, value.clip.handle.toInt(), value.clip.filename)?.let { jpeg ->
                if (!request.isCurrent()) null else MonitorBitmapDecoder.decode(
                    jpeg, MonitorBitmapDecoder.PAGE_EDGE,
                    fallbackOrientation = MediaExifOrientation.learned(value.clip.libraryKey(value.bucket)),
                )
            }
        }
        if (!request.isCurrent()) return null
        thumbnails[request.record.asset.id] = bitmap
        return bitmap
    }
    suspend fun cached(request: MonitorMediaPictureRequest<NikonLibraryClip>): Bitmap? {
        if (!request.isCurrent()) return null
        val value = request.record.payload
        val entry = withContext(Dispatchers.IO) {
            if (!request.isCurrent()) null else cache.completedEntryOrNull(value.bucket, MediaCacheObjectIdentity(value.clip), value.clip.sizeBytes)
        } ?: return null
        if (!request.isCurrent()) return null
        complete[request.record.asset.id] = entry
        val bitmap = withContext(Dispatchers.IO) { decodeCacheBitmap(entry) }
        return bitmap.takeIf { request.isCurrent() }
    }
    suspend fun progressive(publication: MonitorMediaPicturePublication<NikonLibraryClip, Bitmap>): Bitmap? {
        val request = publication.request
        if (!request.isCurrent()) return null
        val value = request.record.payload
        val classification = value.clip.stillPhoto ?: NikonStillPhotoClassification("Photo", NikonStillPreviewStrategy.THUMBNAIL_ONLY)
        val coordinator = MediaTransferCoordinator(prepareTransfer = {
            withContext(Dispatchers.IO) {
                if (!request.isCurrent()) MediaTransferPreparation.Cancelled else prepareMediaObjectTransfer(
                    cacheStore = cache, cameraID = value.bucket, clip = value.clip, objectLabel = "image",
                    bridge = SwiftCoreMediaObjectTransferBridge(connectionOwner), cameraTransferAvailable = cameraTransferAvailable,
                    onResolvedSize = { if (request.isCurrent()) onResolvedObjectSize(value.clip, it) })
            }
        }, stopTransfer = {
            if (cameraTransferAvailable && SwiftCore.isAvailable && connectionOwner != null)
                withContext(Dispatchers.IO) { NikonNative.sessionStopMediaTransfer(connectionOwner) }
        })
        try {
            return when (val prepared = coordinator.prepare()) {
                is MediaTransferPreparation.Ready -> observe(prepared.entry, classification, publication)
                is MediaTransferPreparation.Failed -> {
                    publication.publish(StillPreviewStates.transferFailed(prepared.message,
                        thumbnails[request.record.asset.id] != null).pictureStatus())
                    thumbnails[request.record.asset.id]
                }
                MediaTransferPreparation.Cancelled, MediaTransferPreparation.Loading -> null
            }
        } finally {
            withContext(NonCancellable) { coordinator.close() }
        }
    }
    private suspend fun observe(entry: MediaCacheEntry, classification: NikonStillPhotoClassification,
        publication: MonitorMediaPicturePublication<NikonLibraryClip, Bitmap>): Bitmap? {
        var lastDecodeBytes = -1L
        val request = publication.request
        val thumbnail = thumbnails[request.record.asset.id]
        while (currentCoroutineContext().isActive && publication.isCurrent) {
            val bytes = entry.downloadedBytes
            when (entry.state) {
                MediaCacheState.ACTIVE -> {
                    publication.publish(StillPreviewStates.downloading(classification, entry.progress).pictureStatus())
                    if (classification.previewStrategy == NikonStillPreviewStrategy.PROGRESSIVE && bytes > 0 &&
                        (lastDecodeBytes < 0 || bytes - lastDecodeBytes >= PROGRESSIVE_DECODE_STEP_BYTES)) {
                        val bitmap = withContext(Dispatchers.IO) { decodeCacheBitmap(entry) }
                        if (!publication.isCurrent) return null
                        if (bitmap != null) publication.publish(bitmap)
                        lastDecodeBytes = bytes
                    }
                    delay(200)
                }
                MediaCacheState.COMPLETE -> {
                    complete[request.record.asset.id] = entry
                    val value = request.record.payload
                    val bitmap = withContext(Dispatchers.IO) {
                        val decoded = decodeCacheBitmap(entry)
                        if (request.isCurrent()) MonitorBitmapDecoder.exifOrientation(entry.finalPath.toFile())?.let {
                            MediaExifOrientation.learn(value.clip.libraryKey(value.bucket), it)
                        }
                        decoded
                    }
                    if (!publication.isCurrent) return null
                    publication.publish(if (bitmap != null) StillPreviewUiState.FullPreview.pictureStatus()
                        else StillPreviewStates.decoderUnavailable(classification, thumbnail != null).pictureStatus())
                    if (bitmap == null && thumbnail != null) publication.publish(thumbnail)
                    return bitmap ?: thumbnail
                }
                MediaCacheState.FAILED, MediaCacheState.CANCELLED -> {
                    publication.publish(StillPreviewStates.transferFailed(
                        if (entry.state == MediaCacheState.FAILED) "Camera image transfer failed." else "Camera image transfer was cancelled.",
                        thumbnail != null).pictureStatus())
                    if (thumbnail != null) publication.publish(thumbnail)
                    return thumbnail
                }
            }
        }
        return null
    }
}
private fun StillPreviewUiState.pictureStatus(): MonitorMediaPictureStatus = when (this) {
    StillPreviewUiState.Preparing -> MonitorMediaPictureStatus("Preparing camera thumbnail…", showsRating = false)
    is StillPreviewUiState.Downloading -> MonitorMediaPictureStatus(message, progress, showsRating = false)
    is StillPreviewUiState.ThumbnailFallback -> MonitorMediaPictureStatus(message)
    is StillPreviewUiState.Failed -> MonitorMediaPictureStatus(message)
    StillPreviewUiState.FullPreview, StillPreviewUiState.Closed -> MonitorMediaPictureStatus()
}

/** Decoding thresholds, EXIF interpretation and SDK file choice remain source facts. A finished
 * still decodes as large as the page allows, so 8x zoom shows its own pixels; a partial one
 * refreshes at page size. */
private fun decodeCacheBitmap(entry: MediaCacheEntry): Bitmap? =
    if (entry.state == MediaCacheState.COMPLETE) decodeBitmap(entry.finalPath, full = true)
    else decodeBitmap(entry.partialPath, full = false)

private fun decodeBitmap(path: Path, full: Boolean): Bitmap? {
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null
    return if (full) MonitorBitmapDecoder.decodeFull(path.toFile())
    else MonitorBitmapDecoder.decode(path.toFile(), MonitorBitmapDecoder.PAGE_EDGE)
}
