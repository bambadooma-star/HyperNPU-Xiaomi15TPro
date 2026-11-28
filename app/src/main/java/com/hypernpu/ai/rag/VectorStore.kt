package com.hypernpu.ai.rag

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

data class IndexedPhoto(
    val mediaId: Long,
    val uri: String,
    val displayName: String,
    val relativePath: String,
    val dateTaken: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val blurScore: Float,
    val exposureScore: Float,
    val aestheticScore: Float,
    val tags: String,
    val embedding: FloatArray
)

data class ScoredPhoto(
    val photo: IndexedPhoto,
    val similarity: Float
)

/**
 * Local SQLite vector & metadata store for on-device Visual RAG.
 * Stores 512-dim float32 embeddings as little-endian BLOBs for sub-20ms cosine scan.
 */
class VectorStore(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PHOTOS (
                media_id INTEGER PRIMARY KEY,
                uri TEXT NOT NULL,
                display_name TEXT NOT NULL,
                relative_path TEXT NOT NULL,
                date_taken INTEGER NOT NULL,
                size_bytes INTEGER NOT NULL,
                width INTEGER NOT NULL,
                height INTEGER NOT NULL,
                blur_score REAL NOT NULL,
                exposure_score REAL NOT NULL,
                aesthetic_score REAL NOT NULL,
                tags TEXT NOT NULL,
                embedding BLOB NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_photos_date ON $TABLE_PHOTOS(date_taken DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_PHOTOS")
        onCreate(db)
    }

    fun upsertPhoto(photo: IndexedPhoto) {
        val values = ContentValues().apply {
            put("media_id", photo.mediaId)
            put("uri", photo.uri)
            put("display_name", photo.displayName)
            put("relative_path", photo.relativePath)
            put("date_taken", photo.dateTaken)
            put("size_bytes", photo.sizeBytes)
            put("width", photo.width)
            put("height", photo.height)
            put("blur_score", photo.blurScore)
            put("exposure_score", photo.exposureScore)
            put("aesthetic_score", photo.aestheticScore)
            put("tags", photo.tags)
            put("embedding", floatArrayToBytes(photo.embedding))
        }
        writableDatabase.insertWithOnConflict(TABLE_PHOTOS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getIndexedCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE_PHOTOS", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun getIndexedIds(): Set<Long> {
        val ids = HashSet<Long>()
        readableDatabase.rawQuery("SELECT media_id FROM $TABLE_PHOTOS", null).use { c ->
            while (c.moveToNext()) ids.add(c.getLong(0))
        }
        return ids
    }

    fun deleteByIds(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        val placeholders = ids.joinToString(",") { "?" }
        val args = ids.map { it.toString() }.toTypedArray()
        writableDatabase.delete(TABLE_PHOTOS, "media_id IN ($placeholders)", args)
    }

    fun searchTopK(queryEmbedding: FloatArray, limit: Int = 30): List<ScoredPhoto> {
        val results = mutableListOf<ScoredPhoto>()
        readableDatabase.rawQuery("SELECT * FROM $TABLE_PHOTOS", null).use { c ->
            while (c.moveToNext()) {
                val photo = cursorToPhoto(c)
                val sim = cosineSimilarity(queryEmbedding, photo.embedding)
                results += ScoredPhoto(photo, sim)
            }
        }
        return results.sortedByDescending { it.similarity }.take(limit)
    }

    fun searchByKeywords(tokens: List<String>, limit: Int = 30): List<ScoredPhoto> {
        val all = mutableListOf<ScoredPhoto>()
        val lowerTokens = tokens.map { it.lowercase().trim() }.filter { it.isNotEmpty() }
        readableDatabase.rawQuery("SELECT * FROM $TABLE_PHOTOS ORDER BY date_taken DESC", null).use { c ->
            while (c.moveToNext()) {
                val photo = cursorToPhoto(c)
                val haystack = "${photo.displayName} ${photo.relativePath} ${photo.tags}".lowercase()
                val matches = if (lowerTokens.isEmpty()) 1 else lowerTokens.count { haystack.contains(it) }
                if (matches > 0) {
                    val score = (matches.toFloat() / maxOf(1, lowerTokens.size)).coerceIn(0.1f, 0.99f)
                    all += ScoredPhoto(photo, score)
                }
            }
        }
        return all.sortedByDescending { it.similarity }.take(limit)
    }

    private fun cursorToPhoto(c: android.database.Cursor): IndexedPhoto {
        return IndexedPhoto(
            mediaId = c.getLong(c.getColumnIndexOrThrow("media_id")),
            uri = c.getString(c.getColumnIndexOrThrow("uri")),
            displayName = c.getString(c.getColumnIndexOrThrow("display_name")),
            relativePath = c.getString(c.getColumnIndexOrThrow("relative_path")),
            dateTaken = c.getLong(c.getColumnIndexOrThrow("date_taken")),
            sizeBytes = c.getLong(c.getColumnIndexOrThrow("size_bytes")),
            width = c.getInt(c.getColumnIndexOrThrow("width")),
            height = c.getInt(c.getColumnIndexOrThrow("height")),
            blurScore = c.getFloat(c.getColumnIndexOrThrow("blur_score")),
            exposureScore = c.getFloat(c.getColumnIndexOrThrow("exposure_score")),
            aestheticScore = c.getFloat(c.getColumnIndexOrThrow("aesthetic_score")),
            tags = c.getString(c.getColumnIndexOrThrow("tags")),
            embedding = bytesToFloatArray(c.getBlob(c.getColumnIndexOrThrow("embedding")))
        )
    }

    companion object {
        private const val DB_NAME = "hypernpu_vectors.db"
        private const val DB_VERSION = 1
        private const val TABLE_PHOTOS = "photo_vectors"

        fun floatArrayToBytes(arr: FloatArray): ByteArray {
            val buf = ByteBuffer.allocate(arr.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in arr) buf.putFloat(v)
            return buf.array()
        }

        fun bytesToFloatArray(bytes: ByteArray): FloatArray {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val arr = FloatArray(bytes.size / 4)
            for (i in arr.indices) arr[i] = buf.getFloat()
            return arr
        }

        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            if (a.isEmpty() || a.size != b.size) return 0f
            var dot = 0.0
            var normA = 0.0
            var normB = 0.0
            for (i in a.indices) {
                val va = a[i].toDouble()
                val vb = b[i].toDouble()
                dot += va * vb
                normA += va * va
                normB += vb * vb
            }
            val denom = sqrt(normA) * sqrt(normB)
            return if (denom > 1e-8) (dot / denom).toFloat() else 0f
        }
    }
}
