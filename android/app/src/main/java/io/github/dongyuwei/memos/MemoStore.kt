package io.github.dongyuwei.memos

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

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
class MemoStore(context: Context) : SQLiteOpenHelper(context, "memos.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE memos (
                id TEXT PRIMARY KEY,
                content TEXT NOT NULL DEFAULT '',
                visibility TEXT NOT NULL DEFAULT 'PRIVATE',
                create_time TEXT NOT NULL DEFAULT '',
                update_time TEXT NOT NULL DEFAULT '',
                state TEXT NOT NULL DEFAULT '$STATE_SYNCED'
            )"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    private val columns = "id, content, visibility, create_time, update_time, state"

    private fun row(c: Cursor) = LocalMemo(
        Memo(
            name = "memos/${c.getString(0)}",
            content = c.getString(1),
            visibility = c.getString(2),
            createTime = c.getString(3),
            updateTime = c.getString(4),
        ),
        c.getString(5),
    )

    fun list(): List<LocalMemo> =
        readableDatabase.rawQuery(
            "SELECT $columns FROM memos ORDER BY state = '$STATE_DRAFT' DESC, update_time DESC, create_time DESC", null
        ).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }

    fun get(id: String): LocalMemo? =
        readableDatabase.rawQuery("SELECT $columns FROM memos WHERE id = ?", arrayOf(id))
            .use { c -> if (c.moveToFirst()) row(c) else null }

    fun drafts(): List<LocalMemo> = list().filter { it.isDraft }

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
        return readableDatabase.rawQuery(
            "SELECT $columns FROM memos WHERE $where ORDER BY state = '$STATE_DRAFT' DESC, update_time DESC, create_time DESC", args
        ).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }
    }

    private fun valuesOf(m: Memo, state: String) = ContentValues().apply {
        put("id", m.id)
        put("content", m.content)
        put("visibility", m.visibility)
        put("create_time", m.createTime)
        put("update_time", m.updateTime)
        put("state", state)
    }

    fun upsert(m: Memo, state: String = STATE_SYNCED) {
        writableDatabase.insertWithOnConflict("memos", null, valuesOf(m, state), SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Creates a local-only row; returns its id ("local_..."). */
    fun insertDraft(content: String): String {
        val id = "local_${System.currentTimeMillis()}_${(0..999).random()}"
        upsert(Memo(name = "memos/$id", content = content), STATE_DRAFT)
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
}