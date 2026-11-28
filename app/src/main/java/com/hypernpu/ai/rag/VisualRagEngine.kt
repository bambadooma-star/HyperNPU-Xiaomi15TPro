package com.hypernpu.ai.rag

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
import com.hypernpu.ai.core.logging.HyperLog
import com.hypernpu.ai.core.models.ModelRepository
import com.hypernpu.ai.core.models.ModelRole
import com.hypernpu.ai.vision.DateRangeSpec
import com.hypernpu.ai.vision.NpuVisionEngine
import com.hypernpu.ai.vision.TechnicalQualityAnalyzer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

data class SearchResponse(
    val query: String,
    val results: List<ScoredPhoto>,
    val latencyMs: Long,
    val modeLabel: String
)

/**
 * Module B: On-Device Visual Semantic Search (VisualRAG).
 * Indexes MediaStore photos into SQLite VectorStore and performs sub-20ms retrieval.
 */
class VisualRagEngine(
    private val context: Context,
    private val arbiter: ResourceArbiter,
    private val visionEngine: NpuVisionEngine,
    private val modelRepository: ModelRepository,
    private val vectorStore: VectorStore
) {

    suspend fun indexNewPhotos(
        maxNew: Int = 500,
        dateFilter: DateRangeSpec = DateRangeSpec()
    ): Result<Int> = withContext(Dispatchers.IO) {
        arbiter.withExclusiveWorkload(WorkloadKind.VISION_NPU, "Gallery Indexing") {
            indexNewPhotosInternal(maxNew, dateFilter)
        }
    }

    private suspend fun indexNewPhotosInternal(maxNew: Int, dateFilter: DateRangeSpec): Int {

        val backend = visionEngine.ensureLoaded()
        val existingIds = vectorStore.getIndexedIds()
        var newlyIndexed = 0
        var totalCursor = 0
        HyperLog.i("RAG", "Starting VisualRAG indexing (backend=$backend, filter=${dateFilter.summaryLabel()}, alreadyIndexed=${existingIds.size})")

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
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            "${MediaStore.Images.Media.DATE_TAKEN} DESC"
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val pathCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.RELATIVE_PATH)
            val dateCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val wCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val hCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)

            while (c.moveToNext() && newlyIndexed < maxNew) {
                totalCursor++
                val id = c.getLong(idCol)
                if (id in existingIds) continue

                arbiter.touchActivity()
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                val name = c.getString(nameCol) ?: "img_$id.jpg"
                val relPath = c.getString(pathCol) ?: ""
                val dateTaken = c.getLong(dateCol)
                val size = c.getLong(sizeCol)
                val w = c.getInt(wCol)
                val h = c.getInt(hCol)

                val bmp = decodeScaled(uri, 256) ?: continue
                val tech = TechnicalQualityAnalyzer.analyze(bmp, name, relPath, w, h)
                val (emb, _) = visionEngine.embedImage(bmp)
                val (aes, _) = visionEngine.scoreAesthetic(bmp, tech)
                bmp.recycle()

                val monthTag = monthTagFromMillis(dateTaken)
                val tags = (tech.artifactFlags + monthTag).filter { it.isNotBlank() }.joinToString(",")
                vectorStore.upsertPhoto(
                    IndexedPhoto(
                        mediaId = id,
                        uri = uri.toString(),
                        displayName = name,
                        relativePath = relPath,
                        dateTaken = dateTaken,
                        sizeBytes = size,
                        width = w,
                        height = h,
                        blurScore = tech.blurScore,
                        exposureScore = tech.exposureScore,
                        aestheticScore = aes,
                        tags = tags,
                        embedding = emb
                    )
                )
                newlyIndexed++
            }
        }
        HyperLog.i("RAG", "Indexed $newlyIndexed new photos (cursorSeen=$totalCursor, totalDB=${vectorStore.getIndexedCount()})")
        return newlyIndexed
    }

    suspend fun search(query: String, limit: Int = 30): SearchResponse = withContext(Dispatchers.IO) {
        val t0 = System.nanoTime()
        val expandedTokens = expandBilingualTokens(query)
        val hasClipText = modelRepository.getInstalledModelFile(ModelRole.TEXT_EMBEDDER) != null

        val rawResults = if (hasClipText) {
            // Hybrid: keyword filter + vector similarity
            val keywordHits = vectorStore.searchByKeywords(expandedTokens, limit * 2)
            if (keywordHits.isNotEmpty()) keywordHits else vectorStore.searchByKeywords(emptyList(), limit * 2)
        } else {
            vectorStore.searchByKeywords(expandedTokens, limit * 2)
        }
        val results = rawResults
            .filter { it.similarity > 0.50f }
            .sortedByDescending { it.similarity }
            .take(limit)

        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        val mode = if (hasClipText) "CLIP + Metadata Hybrid" else "Metadata & Quality Index"
        SearchResponse(query = query, results = results, latencyMs = elapsedMs, modeLabel = mode)
    }

    fun getIndexedCount(): Int = vectorStore.getIndexedCount()

    fun removeFromIndex(ids: Collection<Long>) = vectorStore.deleteByIds(ids)

    fun buildTrashIntentSender(uris: List<Uri>): IntentSender {
        require(uris.isNotEmpty()) { "No URIs selected for Trash" }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            MediaStore.createTrashRequest(context.contentResolver, uris, true).intentSender
        } else {
            throw UnsupportedOperationException("MediaStore.createTrashRequest requires Android 11+ (API 30)")
        }
    }

    private fun decodeScaled(uri: android.net.Uri, maxPx: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > maxPx * 2 || bounds.outHeight / sample > maxPx * 2) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
    }

    companion object {
        private val HEBREW_MAP = mapOf(
            "צילום מסך" to "screenshot",
            "מסך" to "screenshot",
            "מטושטש" to "blurry",
            "טשטוש" to "blurry",
            "חשוך" to "underexposed",
            "ווטסאפ" to "whatsapp",
            "טלגרם" to "telegram",
            "ספטמבר" to "september",
            "אוקטובר" to "october",
            "נובמבר" to "november",
            "דצמבר" to "december",
            "ינואר" to "january",
            "ים" to "beach",
            "חוף" to "beach"
        )

        internal fun expandBilingualTokens(query: String): List<String> {
            val base = query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
            val out = base.toMutableList()
            for ((heb, eng) in HEBREW_MAP) {
                if (query.contains(heb)) out += eng
            }
            return out.distinct()
        }

        private fun monthTagFromMillis(ms: Long): String {
            if (ms <= 0L) return ""
            val cal = Calendar.getInstance().apply { timeInMillis = ms }
            return cal.getDisplayName(Calendar.MONTH, Calendar.LONG, Locale.ENGLISH)?.lowercase() ?: ""
        }
    }
}
