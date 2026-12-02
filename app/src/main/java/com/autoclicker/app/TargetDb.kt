package com.autoclicker.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Rect

/** Local SQLite database that stores all click targets. */
class TargetDb(context: Context) : SQLiteOpenHelper(context, "autoclicker.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE targets (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "name TEXT NOT NULL," +
                "label TEXT NOT NULL," +
                "l INTEGER, t INTEGER, r INTEGER, b INTEGER," +
                "enabled INTEGER NOT NULL DEFAULT 1)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun all(): List<Target> {
        val out = mutableListOf<Target>()
        readableDatabase.query("targets", null, null, null, null, null, "id ASC").use { c ->
            while (c.moveToNext()) {
                out.add(
                    Target(
                        id = c.getLong(0),
                        name = c.getString(1),
                        label = c.getString(2),
                        rect = Rect(c.getInt(3), c.getInt(4), c.getInt(5), c.getInt(6)),
                        enabled = c.getInt(7) == 1
                    )
                )
            }
        }
        return out
    }

    fun insert(name: String, label: String, rect: Rect): Long {
        val cv = ContentValues().apply {
            put("name", name)
            put("label", label)
            put("l", rect.left)
            put("t", rect.top)
            put("r", rect.right)
            put("b", rect.bottom)
            put("enabled", 1)
        }
        return writableDatabase.insert("targets", null, cv)
    }

    fun setEnabled(id: Long, on: Boolean) {
        val cv = ContentValues().apply { put("enabled", if (on) 1 else 0) }
        writableDatabase.update("targets", cv, "id = ?", arrayOf(id.toString()))
    }

    fun delete(id: Long) {
        writableDatabase.delete("targets", "id = ?", arrayOf(id.toString()))
    }
}
