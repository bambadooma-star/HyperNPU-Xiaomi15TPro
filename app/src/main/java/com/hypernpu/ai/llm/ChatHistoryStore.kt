package com.hypernpu.ai.llm

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class ChatSession(
    val id: Long,
    val title: String,
    val updatedAt: Long,
    val messageCount: Int
)

data class StoredChatMessage(
    val id: Long,
    val sessionId: Long,
    val isUser: Boolean,
    val text: String,
    val thoughtText: String?,
    val toolBadge: String?,
    val createdAt: Long
)

/**
 * Persistent SQLite store for Chat sessions & message history (`hypernpu_chats.db`).
 */
class ChatHistoryStore(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SESSIONS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_MESSAGES (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                is_user INTEGER NOT NULL,
                text TEXT NOT NULL,
                thought_text TEXT,
                tool_badge TEXT,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_msg_session ON $TABLE_MESSAGES(session_id, created_at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_MESSAGES")
        db.execSQL("DROP TABLE IF EXISTS $TABLE_SESSIONS")
        onCreate(db)
    }

    fun createSession(title: String = DEFAULT_TITLE): ChatSession {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("title", title)
            put("updated_at", now)
        }
        val id = writableDatabase.insert(TABLE_SESSIONS, null, cv)
        return ChatSession(id = id, title = title, updatedAt = now, messageCount = 0)
    }

    fun listSessions(): List<ChatSession> {
        val out = mutableListOf<ChatSession>()
        val sql = """
            SELECT s.id, s.title, s.updated_at, COUNT(m.id) AS msg_count
            FROM $TABLE_SESSIONS s
            LEFT JOIN $TABLE_MESSAGES m ON s.id = m.session_id
            GROUP BY s.id
            ORDER BY s.updated_at DESC
        """.trimIndent()
        readableDatabase.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) {
                out += ChatSession(
                    id = c.getLong(0),
                    title = c.getString(1),
                    updatedAt = c.getLong(2),
                    messageCount = c.getInt(3)
                )
            }
        }
        return out
    }

    fun getMessages(sessionId: Long): List<StoredChatMessage> {
        val out = mutableListOf<StoredChatMessage>()
        readableDatabase.rawQuery(
            "SELECT id, session_id, is_user, text, thought_text, tool_badge, created_at FROM $TABLE_MESSAGES WHERE session_id = ? ORDER BY created_at ASC, id ASC",
            arrayOf(sessionId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out += StoredChatMessage(
                    id = c.getLong(0),
                    sessionId = c.getLong(1),
                    isUser = c.getInt(2) == 1,
                    text = c.getString(3),
                    thoughtText = c.getString(4),
                    toolBadge = c.getString(5),
                    createdAt = c.getLong(6)
                )
            }
        }
        return out
    }

    fun appendMessage(
        sessionId: Long,
        isUser: Boolean,
        text: String,
        thoughtText: String? = null,
        toolBadge: String? = null
    ) {
        val now = System.currentTimeMillis()
        val db = writableDatabase
        val msgCv = ContentValues().apply {
            put("session_id", sessionId)
            put("is_user", if (isUser) 1 else 0)
            put("text", text)
            put("thought_text", thoughtText)
            put("tool_badge", toolBadge)
            put("created_at", now)
        }
        db.insert(TABLE_MESSAGES, null, msgCv)

        val sessCv = ContentValues().apply { put("updated_at", now) }
        if (isUser) {
            val currentTitle = readableDatabase.rawQuery(
                "SELECT title FROM $TABLE_SESSIONS WHERE id = ?",
                arrayOf(sessionId.toString())
            ).use { c -> if (c.moveToFirst()) c.getString(0) else DEFAULT_TITLE }
            if (currentTitle == DEFAULT_TITLE) {
                sessCv.put("title", text.trim().take(44).ifBlank { DEFAULT_TITLE })
            }
        }
        db.update(TABLE_SESSIONS, sessCv, "id = ?", arrayOf(sessionId.toString()))
    }

    fun deleteSession(sessionId: Long) {
        val db = writableDatabase
        db.delete(TABLE_MESSAGES, "session_id = ?", arrayOf(sessionId.toString()))
        db.delete(TABLE_SESSIONS, "id = ?", arrayOf(sessionId.toString()))
    }

    companion object {
        private const val DB_NAME = "hypernpu_chats.db"
        private const val DB_VERSION = 1
        private const val TABLE_SESSIONS = "chat_sessions"
        private const val TABLE_MESSAGES = "chat_messages"
        const val DEFAULT_TITLE = "New Chat"
    }
}
