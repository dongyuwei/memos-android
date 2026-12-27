package io.github.dongyuwei.memos

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.serialization.json.Json

const val STATE_SYNCED = "synced"
const val STATE_DRAFT = "draft" // local-only or edited while offline; upload pending

/** A memo plus its local sync state. */
data class LocalMemo(val memo: Memo, val state: String) {
    val id: String get() = memo.id
    val isDraft: Boolean get() = state == STATE_DRAFT
}

/**
 * Local cache in the framework SQLite. Column names mirror memos' own fields
 * (content/visibility/create_time/update_time) plus a local `state`; the full
 * memos schema is out of scope because access is REST-only.
 */
class MemoStore(context: Context) : SQLiteOpenHelper(context, "memos.db", null, 4) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE memos (
                id TEXT PRIMARY KEY,
                content TEXT NOT NULL DEFAULT '',
                visibility TEXT NOT NULL DEFAULT 'PRIVATE',
                create_time TEXT NOT NULL DEFAULT '',
                update_time TEXT NOT NULL DEFAULT '',
                state TEXT NOT NULL DEFAULT '$STATE_SYNCED',
                attachments TEXT NOT NULL DEFAULT '',
                parent TEXT NOT NULL DEFAULT '',
                comment_count INTEGER NOT NULL DEFAULT 0
            )"""
        )
        db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1 -> v2: 附件列表（JSON 字符串）。
        if (oldVersion < 2) db.execSQL("ALTER TABLE memos ADD COLUMN attachments TEXT NOT NULL DEFAULT ''")
        // v2 -> v3: 评论就是带 parent 的 memo（26.10 起）；comment_count 给卡片上的徽标。
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE memos ADD COLUMN parent TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE memos ADD COLUMN comment_count INTEGER NOT NULL DEFAULT 0")
        }
        // v3 -> v4: meta 键值表——本地同步状态（增量同步阈值）。不存配置文件：
        // 配置保存会重写它，而阈值需要跨启动存活、且配置变更时显式清除。
        if (oldVersion < 4) db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }

    private val columns = "id, content, visibility, create_time, update_time, state, attachments, parent, comment_count"

    private fun row(c: Cursor) = LocalMemo(
        Memo(
            name = "memos/${c.getString(0)}",
            content = c.getString(1),
            visibility = c.getString(2),
            createTime = c.getString(3),
            updateTime = c.getString(4),
            attachments = parseAttachments(c.getString(6)),
            parent = c.getString(7),
            commentCount = c.getInt(8),
        ),
        c.getString(5),
    )

    /** Top-level memos only: comments live in their memo's screen, not the list. */
    fun list(): List<LocalMemo> = query("SELECT $columns FROM memos WHERE parent = '' ORDER BY state = '$STATE_DRAFT' DESC, update_time DESC, create_time DESC")

    /** Comments on one memo, oldest first. */
    fun commentsOf(parentId: String): List<LocalMemo> =
        query("SELECT $columns FROM memos WHERE parent = ? ORDER BY create_time ASC", "memos/$parentId")

    fun get(id: String): LocalMemo? =
        readableDatabase.rawQuery("SELECT $columns FROM memos WHERE id = ?", arrayOf(id))
            .use { c -> if (c.moveToFirst()) row(c) else null }

    /** 待上传的本地改动：新备忘、离线改过的备忘、离线发的评论都在里面（评论 parent 非空）。 */
    fun drafts(): List<LocalMemo> =
        query("SELECT $columns FROM memos WHERE state = '$STATE_DRAFT' ORDER BY create_time ASC")

    /**
     * Multi-keyword fuzzy search over the local cache: every keyword must
     * match (SQL AND, case-insensitive substring). LIKE wildcards in the
     * keywords are escaped so they match literally.
     */
    fun search(keywords: List<String>): List<LocalMemo> {
        val kws = keywords.map { it.trim() }.filter { it.isNotEmpty() }
        if (kws.isEmpty()) return list()
        val where = kws.joinToString(" AND ") { "content LIKE ? ESCAPE '\\'" }
        val args = kws.map { kw ->
            "%" + kw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        }.toTypedArray()
        return query(
            "SELECT $columns FROM memos WHERE parent = '' AND $where ORDER BY state = '$STATE_DRAFT' DESC, update_time DESC, create_time DESC", *args
        )
    }

    private fun query(sql: String, vararg args: String): List<LocalMemo> =
        readableDatabase.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }

    private fun valuesOf(m: Memo, state: String) = ContentValues().apply {
        put("id", m.id)
        put("content", m.content)
        put("visibility", m.visibility)
        put("create_time", m.createTime)
        put("update_time", m.updateTime)
        put("state", state)
        put("attachments", json.encodeToString(m.attachments))
        put("parent", m.parent)
        put("comment_count", m.commentCount)
    }

    fun upsert(m: Memo, state: String = STATE_SYNCED) {
        writableDatabase.insertWithOnConflict("memos", null, valuesOf(m, state), SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Batch upsert in one transaction — per-row autocommit is ~7x slower (fsync per row). */
    fun upsertAll(memos: List<Memo>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            memos.forEach { db.insertWithOnConflict("memos", null, valuesOf(it, STATE_SYNCED), SQLiteDatabase.CONFLICT_REPLACE) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Creates a local-only row; returns its id ("local_..."). parent != "" 即离线发的评论。 */
    fun insertDraft(content: String, parent: String = ""): String {
        val id = "local_${System.currentTimeMillis()}_${(0..999).random()}"
        upsert(Memo(name = "memos/$id", content = content, parent = parent), STATE_DRAFT)
        return id
    }

    /** Offline edit of an existing memo: keep server id, mark upload pending. */
    fun saveOfflineDraft(id: String, content: String) {
        writableDatabase.execSQL(
            "UPDATE memos SET content = ?, state = '$STATE_DRAFT' WHERE id = ?", arrayOf(content, id)
        )
    }

    /** After a draft was created on the server: swap the local row for the server one. */
    fun adoptAfterCreate(localId: String, created: Memo) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("memos", "id = ?", arrayOf(localId))
            db.insertWithOnConflict("memos", null, valuesOf(created, STATE_SYNCED), SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteLocal(id: String) {
        writableDatabase.delete("memos", "id = ?", arrayOf(id))
    }

    /**
     * Drop synced rows the server no longer has (deleted on web/another device).
     * Only call with a COMPLETE server list. Drafts stay: local_ rows are pending
     * upload, offline-edited rows still hold unsent content.
     */
    fun pruneSyncedMissing(serverIds: Collection<String>) {
        val db = writableDatabase
        if (serverIds.isEmpty()) {
            db.delete("memos", "state = ?", arrayOf(STATE_SYNCED))
            return
        }
        val ids = serverIds.toTypedArray()
        db.delete(
            "memos",
            "state = ? AND id NOT IN (${ids.joinToString(",") { "?" }})",
            arrayOf(STATE_SYNCED) + ids,
        )
    }

    /** 本地同步状态（如增量同步阈值）；没存过返回 null。 */
    fun getMeta(key: String): String? =
        readableDatabase.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key))
            .use { c -> if (c.moveToFirst()) c.getString(0) else null }

    fun setMeta(key: String, value: String) {
        writableDatabase.insertWithOnConflict(
            "meta", null,
            ContentValues().apply { put("key", key); put("value", value) },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun clearMeta(key: String) {
        writableDatabase.delete("meta", "key = ?", arrayOf(key))
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** 空串/坏 JSON 都当无附件，不让一条脏数据弄崩整个列表。 */
        fun parseAttachments(s: String): List<Attachment> =
            if (s.isEmpty()) emptyList()
            else runCatching { json.decodeFromString<List<Attachment>>(s) }.getOrDefault(emptyList())
    }
}