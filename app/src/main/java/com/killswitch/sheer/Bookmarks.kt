package com.killswitch.sheer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors

/** Pages the person chose to keep, in a small database on the phone and nowhere else. Same shape as [History], separate file. */
object Bookmarks {
    class Mark(val url: String, val title: String, val added: Long, val folder: Int = 0)

    /** A folder of bookmarks. [count] is how many bookmarks are in it. */
    class Folder(val id: Int, val name: String, val count: Int)

    private class Db(c: Context) : SQLiteOpenHelper(c, "bookmarks.db", null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE marks (url TEXT PRIMARY KEY, title TEXT NOT NULL DEFAULT '', added INTEGER NOT NULL, folder INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE INDEX marks_added ON marks(added)")
            db.execSQL("CREATE TABLE folders (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL)")
        }

        // Version 2 added folders. Every bookmark made before it stays where it was, at the top level (folder 0).
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE marks ADD COLUMN folder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS folders (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL)")
            }
        }
    }

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var db: Db? = null

    /** Goes up after every change, so a screen showing the list knows to read it again. */
    var version by mutableIntStateOf(0)
        private set

    private fun db(c: Context): SQLiteDatabase {
        val d = db ?: synchronized(this) { db ?: Db(c.applicationContext).also { db = it } }
        return d.writableDatabase
    }

    private fun changed() { main.post { version++ } }

    fun add(c: Context, url: String, title: String, folder: Int = 0) {
        io.execute {
            runCatching {
                db(c).execSQL("INSERT OR REPLACE INTO marks(url, title, added, folder) VALUES(?, ?, ?, ?)", arrayOf<Any>(url, title, System.currentTimeMillis(), folder))
                changed()
            }
        }
    }

    fun addFolder(c: Context, name: String) {
        io.execute { runCatching { db(c).execSQL("INSERT INTO folders(name) VALUES(?)", arrayOf<Any>(name)); changed() } }
    }

    fun renameFolder(c: Context, id: Int, name: String) {
        io.execute { runCatching { db(c).execSQL("UPDATE folders SET name = ? WHERE id = ?", arrayOf<Any>(name, id)); changed() } }
    }

    /** The folder goes away; its bookmarks are kept and move to the top level. */
    fun removeFolder(c: Context, id: Int) {
        io.execute {
            runCatching {
                val d = db(c)
                d.beginTransaction()
                try {
                    d.execSQL("UPDATE marks SET folder = 0 WHERE folder = ?", arrayOf<Any>(id))
                    d.execSQL("DELETE FROM folders WHERE id = ?", arrayOf<Any>(id))
                    d.setTransactionSuccessful()
                } finally { d.endTransaction() }
                changed()
            }
        }
    }

    /** Moves a bookmark into a folder, or to the top level with folder 0. */
    fun move(c: Context, url: String, folder: Int) {
        io.execute { runCatching { db(c).execSQL("UPDATE marks SET folder = ? WHERE url = ?", arrayOf<Any>(folder, url)); changed() } }
    }

    /** Every folder with its bookmark count, by name. Call from a background thread. */
    fun folders(c: Context): List<Folder> {
        val out = ArrayList<Folder>()
        runCatching {
            db(c).rawQuery("SELECT f.id, f.name, (SELECT COUNT(*) FROM marks m WHERE m.folder = f.id) FROM folders f ORDER BY f.name COLLATE NOCASE", null)
                .use { cur -> while (cur.moveToNext()) out.add(Folder(cur.getInt(0), cur.getString(1), cur.getInt(2))) }
        }
        return out
    }

    /** Adds many at once (an import). Pages already kept stay as they are. [done] gets how many were new, on the main thread. */
    /**
     * Imports bookmarks with their folders. A folder with the same name is reused and a missing one is made. A bookmark that is already here is left
     * where it is. [done] gets how many were new.
     */
    fun importRows(c: Context, rows: List<DataExportFormat.BookmarkRow>, done: (Int) -> Unit) {
        io.execute {
            var n = 0
            runCatching {
                val d = db(c)
                d.beginTransaction()
                try {
                    val ids = HashMap<String, Int>()
                    d.rawQuery("SELECT id, name FROM folders", null).use { cur -> while (cur.moveToNext()) ids.putIfAbsent(cur.getString(1), cur.getInt(0)) }
                    val st = d.compileStatement("INSERT OR IGNORE INTO marks(url, title, added, folder) VALUES(?, ?, ?, ?)")
                    for (r in rows) {
                        val folder = if (r.folder.isEmpty()) 0 else ids.getOrPut(r.folder) {
                            val fs = d.compileStatement("INSERT INTO folders(name) VALUES(?)")
                            fs.bindString(1, r.folder)
                            fs.executeInsert().toInt()
                        }
                        st.clearBindings(); st.bindString(1, r.url); st.bindString(2, r.title); st.bindLong(3, r.added); st.bindLong(4, folder.toLong())
                        if (st.executeInsert() != -1L) n++
                    }
                    d.setTransactionSuccessful()
                } finally { d.endTransaction() }
                changed()
            }
            main.post { done(n) }
        }
    }

    fun addAll(c: Context, items: List<Mark>, done: (Int) -> Unit) {
        io.execute {
            var n = 0
            runCatching {
                val d = db(c)
                d.beginTransaction()
                try {
                    val st = d.compileStatement("INSERT OR IGNORE INTO marks(url, title, added) VALUES(?, ?, ?)")
                    for (m in items) {
                        st.clearBindings(); st.bindString(1, m.url); st.bindString(2, m.title); st.bindLong(3, m.added)
                        if (st.executeInsert() != -1L) n++
                    }
                    d.setTransactionSuccessful()
                } finally { d.endTransaction() }
                changed()
            }
            main.post { done(n) }
        }
    }

    fun remove(c: Context, url: String) {
        io.execute { runCatching { db(c).execSQL("DELETE FROM marks WHERE url = ?", arrayOf<Any>(url)); changed() } }
    }

    /** Is this page kept? The answer comes back on the main thread. */
    fun has(c: Context, url: String, done: (Boolean) -> Unit) {
        io.execute {
            val yes = runCatching {
                db(c).rawQuery("SELECT 1 FROM marks WHERE url = ? LIMIT 1", arrayOf(url)).use { it.moveToFirst() }
            }.getOrDefault(false)
            main.post { done(yes) }
        }
    }

    /**
     * Newest first. [text] filters on the title and the address. [folder] is -1 for every bookmark in every folder (a search), or the folder
     * to list (0 is the top level). Call from a background thread.
     */
    fun query(c: Context, text: String, limit: Int, folder: Int = -1): List<Mark> {
        val out = ArrayList<Mark>()
        runCatching {
            val like = "%" + text.replace("%", "").replace("_", "") + "%"
            val where = ArrayList<String>()
            val args = ArrayList<String>()
            if (text.isNotEmpty()) { where.add("(title LIKE ? OR url LIKE ?)"); args.add(like); args.add(like) }
            if (folder >= 0) { where.add("folder = ?"); args.add(folder.toString()) }
            val sql = "SELECT url, title, added, folder FROM marks" + (if (where.isEmpty()) "" else " WHERE " + where.joinToString(" AND ")) + " ORDER BY added DESC LIMIT ?"
            args.add(limit.toString())
            db(c).rawQuery(sql, args.toTypedArray()).use { cur -> while (cur.moveToNext()) out.add(Mark(cur.getString(0), cur.getString(1), cur.getLong(2), cur.getInt(3))) }
        }
        return out
    }
}
