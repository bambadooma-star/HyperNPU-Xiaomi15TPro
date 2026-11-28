package com.hypernpu.ai.vision

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.hypernpu.ai.core.arbiter.ResourceArbiter
import com.hypernpu.ai.core.arbiter.WorkloadKind
import com.hypernpu.ai.rag.IndexedPhoto
import com.hypernpu.ai.rag.VectorStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.math.abs

data class CurationCandidate(
    val mediaId: Long,
    val uri: Uri,
    val displayName: String,
    val relativePath: String,
    val dateTaken: Long,
    val sizeBytes: Long,
    val blurScore: Float,
    val exposureScore: Float,
    val aestheticScore: Float,
    val combinedScore: Float,
    val reasons: List<String>,
    val selectedForTrash: Boolean = true
)

data class CurationScanProgress(
    val isScanning: Boolean = false,
    val processed: Int = 0,
    val total: Int = 0,
    val stageLabel: String = "Idle",
    val backendLabel: String = ""
)

data class CurationResult(
    val totalScanned: Int,
    val flagged: List<CurationCandidate>,
    val burstDuplicatesCount: Int,
    val reclaimableBytes: Long,
    val backendUsed: String
)

/**
 * Module A: 3-Stage Smart Gallery Curation Engine
 * 1. Fast CPU Technical Filter (Laplacian blur, exposure, screenshots/chat media)
 * 2. Semantic Burst Clustering (60s window + >92% cosine similarity)
 * 3. Aesthetic Scoring (NIMA / MobileNetV3 on NPU 890) -> Bottom X% ranking
 * Uses MediaStore.createTrashRequest() for safe 30-day reversible deletion.
 */
class SmartCurationEngine(
    private val context: Context,
    private val arbiter: ResourceArbiter,
    private val visionEngine: NpuVisionEngine,
    private val vectorStore: VectorStore
) {

    private val _progress = MutableStateFlow(CurationScanProgress())
    val progress: StateFlow<CurationScanProgress> = _progress.asStateFlow()

    @Volatile
    private var cancelRequested = false

    fun cancelScan() {
        cancelRequested = true
    }

    suspend fun scanGallery(
        bottomPercent: Int = 20,
        maxPhotosToScan: Int = 400,
        dateFilter: DateRangeSpec = DateRangeSpec()
    ): Result<CurationResult> = withContext(Dispatchers.IO) {
        arbiter.withExclusiveWorkload(WorkloadKind.VISION_NPU, "Gallery Curation") {
            scanGalleryInternal(bottomPercent, maxPhotosToScan, dateFilter)
        }
    }

    private suspend fun scanGalleryInternal(
        bottomPercent: Int,
        maxPhotosToScan: Int,
        dateFilter: DateRangeSpec
    ): CurationResult {
        cancelRequested = false
        val backendLabel = visionEngine.ensureLoaded()
        val mediaItems = queryRecentImages(maxPhotosToScan, dateFilter)
        if (mediaItems.isEmpty()) {
            _progress.value = CurationScanProgress(isScanning = false, stageLabel = "No photos found")
            return CurationResult(0, emptyList(), 0, 0L, backendLabel)
        }

        _progress.value = CurationScanProgress(
            isScanning = true,
            processed = 0,
            total = mediaItems.size,
            stageLabel = "Stage 1 & 3: Analyzing sharpness, exposure & NPU aesthetics",
            backendLabel = backendLabel
        )

        val analyzed = mutableListOf<AnalyzedPhoto>()
        mediaItems.forEachIndexed { index, item ->
            if (cancelRequested) {
                _progress.value = CurationScanProgress(
                    isScanning = false,
                    processed = index,
                    total = mediaItems.size,
                    stageLabel = "Stopped by user",
                    backendLabel = backendLabel
                )
                return CurationResult(
                    totalScanned = analyzed.size,
                    flagged = emptyList(),
                    burstDuplicatesCount = 0,
                    reclaimableBytes = 0L,
                    backendUsed = backendLabel
                )
            }
            arbiter.touchActivity()
            val itemUri = item.uri ?: return@forEachIndexed
            val bitmap = decodeThumbnail(itemUri, 256)
            if (bitmap != null) {
                val tech = TechnicalQualityAnalyzer.analyze(
                    bitmap = bitmap,
                    displayName = item.displayName,
                    relativePath = item.relativePath,
                    originalWidth = item.width,
                    originalHeight = item.height
                )
                val (embedding, _) = visionEngine.embedImage(bitmap)
                val (aesthetic, _) = visionEngine.scoreAesthetic(bitmap, tech)
                bitmap.recycle()

                val combined = (tech.blurScore * 0.35f + tech.exposureScore * 0.25f + aesthetic * 0.40f)
                analyzed += AnalyzedPhoto(
                    item = item,
                    tech = tech,
                    embedding = embedding,
                    aestheticScore = aesthetic,
                    combinedScore = combined
                )

                // opportunistically cache in VectorStore for instant search
                vectorStore.upsertPhoto(
                    IndexedPhoto(
                        mediaId = item.mediaId,
                        uri = item.uri.toString(),
                        displayName = item.displayName,
                        relativePath = item.relativePath,
                        dateTaken = item.dateTaken,
                        sizeBytes = item.sizeBytes,
                        width = item.width,
                        height = item.height,
                        blurScore = tech.blurScore,
                        exposureScore = tech.exposureScore,
                        aestheticScore = aesthetic,
                        tags = tech.artifactFlags.joinToString(","),
                        embedding = embedding
                    )
                )
            }
            if ((index + 1) % 5 == 0 || index == mediaItems.lastIndex) {
                _progress.value = _progress.value.copy(processed = index + 1)
            }
        }

        _progress.value = _progress.value.copy(
            stageLabel = "Stage 2: Clustering 60s semantic bursts (>92% similarity)"
        )

        val burstDuplicateIds = detectBurstDuplicates(analyzed)
        val candidates = analyzed.map { ap ->
            val reasons = ap.tech.artifactFlags.toMutableList()
            val isBurstDup = ap.item.mediaId in burstDuplicateIds
            if (isBurstDup) reasons += "BURST_DUPLICATE"
            if (ap.aestheticScore < 38f && "LOW_AESTHETIC" !in reasons) reasons += "LOW_AESTHETIC"

            // Penalize burst duplicates so they naturally rank in bottom X%
            val effectiveScore = if (isBurstDup) ap.combinedScore * 0.5f else ap.combinedScore
            CurationCandidate(
                mediaId = ap.item.mediaId,
                uri = requireNotNull(ap.item.uri),
                displayName = ap.item.displayName,
                relativePath = ap.item.relativePath,
                dateTaken = ap.item.dateTaken,
                sizeBytes = ap.item.sizeBytes,
                blurScore = ap.tech.blurScore,
                exposureScore = ap.tech.exposureScore,
                aestheticScore = ap.aestheticScore,
                combinedScore = effectiveScore,
                reasons = if (reasons.isEmpty()) listOf("BOTTOM_PERCENTILE") else reasons
            )
        }

        val targetCount = kotlin.math.round(candidates.size * bottomPercent.coerceIn(5, 60) / 100.0).toInt()
            .coerceIn(if (candidates.isNotEmpty()) 1 else 0, candidates.size)

        val flagged = candidates
            .sortedBy { it.combinedScore }
            .take(targetCount)

        val reclaimable = flagged.sumOf { it.sizeBytes }
        _progress.value = CurationScanProgress(
            isScanning = false,
            processed = mediaItems.size,
            total = mediaItems.size,
            stageLabel = "Done (${flagged.size} flagged)",
            backendLabel = backendLabel
        )

        return CurationResult(
            totalScanned = analyzed.size,
            flagged = flagged,
            burstDuplicatesCount = burstDuplicateIds.size,
            reclaimableBytes = reclaimable,
            backendUsed = backendLabel
        )
    }

    fun buildTrashIntentSender(uris: List<Uri>): IntentSender {
        require(uris.isNotEmpty()) { "No URIs selected for Trash" }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            MediaStore.createTrashRequest(context.contentResolver, uris, true).intentSender
        } else {
            throw UnsupportedOperationException("MediaStore.createTrashRequest requires Android 11+ (API 30)")
        }
    }

    private fun queryRecentImages(limit: Int, dateFilter: DateRangeSpec = DateRangeSpec()): List<MediaItem> {
        val items = mutableListOf<MediaItem>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT
        )
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        dateFilter.minTimestampMillis()?.let {
            clauses += "${MediaStore.Images.Media.DATE_TAKEN} >= ?"
            args += it.toString()
        }
        dateFilter.maxTimestampMillis()?.let {
            clauses += "${MediaStore.Images.Media.DATE_TAKEN} <= ?"
            args += it.toString()
        }
        val selection = if (clauses.isEmpty()) null else clauses.joinToString(" AND ")
        val selectionArgs = if (args.isEmpty()) null else args.toTypedArray()
        val sort = "${MediaStore.Images.Media.DATE_TAKEN} DESC"
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            sort
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val pathCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.RELATIVE_PATH)
            val dateCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val wCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val hCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)

            while (c.moveToNext() && items.size < limit) {
                val id = c.getLong(idCol)
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                items += MediaItem(
                    mediaId = id,
                    uri = uri,
                    displayName = c.getString(nameCol) ?: "image_$id.jpg",
                    relativePath = c.getString(pathCol) ?: "",
                    dateTaken = c.getLong(dateCol),
                    sizeBytes = c.getLong(sizeCol),
                    width = c.getInt(wCol),
                    height = c.getInt(hCol)
                )
            }
        }
        return items
    }

    private fun decodeThumbnail(uri: Uri, targetMaxPx: Int): Bitmap? {
        return runCatching {
            val resolver: ContentResolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while ((bounds.outWidth / sample) > targetMaxPx * 2 || (bounds.outHeight / sample) > targetMaxPx * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
    }

    internal data class MediaItem(
        val mediaId: Long,
        val uri: Uri?,
        val displayName: String,
        val relativePath: String,
        val dateTaken: Long,
        val sizeBytes: Long,
        val width: Int,
        val height: Int
    )

    internal data class AnalyzedPhoto(
        val item: MediaItem,
        val tech: TechnicalQualityMetrics,
        val embedding: FloatArray,
        val aestheticScore: Float,
        val combinedScore: Float
    )

    companion object {
        private const val BURST_WINDOW_MS = 60_000L
        private const val BURST_SIMILARITY_THRESHOLD = 0.92f

        /**
         * Groups photos taken within 60 seconds with >92% cosine similarity.
         * Keeps the single highest combinedScore frame per burst and returns the IDs of duplicates.
         */
        internal fun detectBurstDuplicates(photos: List<AnalyzedPhoto>): Set<Long> {
            if (photos.size < 2) return emptySet()
            val sorted = photos.sortedBy { it.item.dateTaken }
            val visited = BooleanArray(sorted.size)
            val duplicateIds = HashSet<Long>()

            for (i in sorted.indices) {
                if (visited[i]) continue
                val cluster = mutableListOf(sorted[i])
                visited[i] = true

                var j = i + 1
                while (j < sorted.size && abs(sorted[j].item.dateTaken - sorted[i].item.dateTaken) <= BURST_WINDOW_MS) {
                    if (!visited[j]) {
                        val sim = VectorStore.cosineSimilarity(sorted[i].embedding, sorted[j].embedding)
                        if (sim > BURST_SIMILARITY_THRESHOLD) {
                            cluster += sorted[j]
                            visited[j] = true
                        }
                    }
                    j++
                }

                if (cluster.size > 1) {
                    val best = cluster.maxByOrNull { it.combinedScore }
                    cluster.forEach { member ->
                        if (member.item.mediaId != best?.item?.mediaId) {
                            duplicateIds += member.item.mediaId
                        }
                    }
                }
            }
            return duplicateIds
        }
    }
}
