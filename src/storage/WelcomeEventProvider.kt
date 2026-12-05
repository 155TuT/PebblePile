package com.pebblepile.android

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import com.pebblepile.android.algorithm.WelcomeEvent
import com.pebblepile.android.algorithm.initialWelcomeEvents

private val fields = arrayOf("id", "title", "prompt", "icon", "position", "dimension", "direction", "scope")
internal fun welcomeEventsUri(context: Context): Uri = Uri.parse("content://${context.packageName}.welcome-events/events")

private fun WelcomeEvent.values() = ContentValues().apply {
    put("id", id); put("title", title); put("prompt", prompt); put("icon", icon); put("position", position)
    put("dimension", dimension); put("direction", direction); put("scope", scope)
}

private fun ContentValues.event(): WelcomeEvent {
    fun required(key: String) = requireNotNull(getAsString(key)) { "Missing $key" }
    return WelcomeEvent(required("id"), required("title"), required("prompt"), required("icon"),
        required("position").toInt(), getAsString("dimension").orEmpty(), getAsString("direction").orEmpty(),
        getAsString("scope").orEmpty())
}

private fun Cursor.eventValues() = ContentValues().also { values ->
    for (key in fields) values.put(key, getString(getColumnIndexOrThrow(key)))
}

internal fun readWelcomeEvents(context: Context): List<WelcomeEvent> =
    context.contentResolver.query(welcomeEventsUri(context), fields, null, null, null)?.use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.eventValues().event()) }
    }.orEmpty()

private class WelcomeEventDatabase(context: Context) : SQLiteOpenHelper(context, "welcome_events.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE events(id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL,
            prompt TEXT NOT NULL, icon TEXT NOT NULL, position INTEGER NOT NULL, dimension TEXT NOT NULL,
            direction TEXT NOT NULL, scope TEXT NOT NULL)""")
        initialWelcomeEvents.forEach { db.insertOrThrow("events", null, it.values()) }
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        error("Unknown event database version: $oldVersion -> $newVersion")
}

/** Both Android hosts declare a signature permission covering every remote read and write. */
class WelcomeEventProvider : ContentProvider() {
    private lateinit var database: WelcomeEventDatabase
    private val collection get() = welcomeEventsUri(requireNotNull(context))

    override fun onCreate(): Boolean {
        database = WelcomeEventDatabase(requireNotNull(context))
        return true
    }

    private fun id(uri: Uri): String? {
        val parts = uri.pathSegments
        require(uri.authority == collection.authority && parts.size in 1..2 && parts.first() == "events")
        return parts.getOrNull(1)?.also { require(it.matches(Regex("[a-z0-9][a-z0-9_-]{0,63}"))) }
    }
    private fun notifyReaders() = requireNotNull(context).contentResolver.notifyChange(collection, null)

    override fun getType(uri: Uri): String =
        "vnd.android.cursor.${if (id(uri) == null) "dir" else "item"}/vnd.pebblepile.welcome-event"

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
                       sortOrder: String?): Cursor {
        require(selection == null && selectionArgs == null && sortOrder == null)
        require(projection == null || projection.isNotEmpty() && projection.all { it in fields })
        val key = id(uri)
        return database.readableDatabase.query("events", projection ?: fields, key?.let { "id=?" },
            key?.let { arrayOf(it) }, null, null, "position, id").also {
            it.setNotificationUri(requireNotNull(context).contentResolver, collection)
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        require(id(uri) == null && values != null && values.keySet().all { it in fields })
        val event = values.event()
        database.writableDatabase.insertOrThrow("events", null, event.values())
        notifyReaders()
        return Uri.withAppendedPath(collection, event.id)
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        val key = requireNotNull(id(uri))
        require(values != null && values.size() > 0 && values.keySet().all { it in fields && it != "id" })
        require(selection == null && selectionArgs == null)
        val db = database.writableDatabase
        db.beginTransaction()
        val changed = try {
            val existing = db.query("events", fields, "id=?", arrayOf(key), null, null, null).use {
                if (it.moveToFirst()) it.eventValues() else null
            }
            val count = if (existing == null) 0 else {
                existing.putAll(values)
                db.update("events", existing.event().values(), "id=?", arrayOf(key))
            }
            db.setTransactionSuccessful()
            count
        } finally {
            db.endTransaction()
        }
        if (changed != 0) notifyReaders()
        return changed
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        val key = requireNotNull(id(uri))
        require(selection == null && selectionArgs == null)
        val count = database.writableDatabase.delete("events", "id=?", arrayOf(key))
        if (count != 0) notifyReaders()
        return count
    }
}
