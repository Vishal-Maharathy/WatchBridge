package com.watchbridge.wear

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Persistent queue of health messages the iPhone hasn't acknowledged yet.
 * Survives app restarts and disconnects; entries are removed only once the
 * iPhone confirms they were written to Apple Health.
 */
class Outbox(context: Context) {
    data class Entry(val id: Long, val line: String)

    private val file = File(context.filesDir, "outbox.jsonl")
    private val prefs = context.getSharedPreferences("outbox", Context.MODE_PRIVATE)
    private val items = ArrayDeque<Entry>()
    private var nextId = prefs.getLong("nextId", 1L)

    /** Random per-install id so Apple Health de-duplication keys never collide after a reinstall. */
    private val sourceId: String = prefs.getString("src", null)
        ?: UUID.randomUUID().toString().take(8).also { prefs.edit().putString("src", it).apply() }

    init {
        if (file.exists()) file.forEachLine { line ->
            runCatching { JSONObject(line).getLong("id") }.getOrNull()?.let { items.addLast(Entry(it, line)) }
        }
        items.lastOrNull()?.let { if (it.id >= nextId) nextId = it.id + 1 }
    }

    val size: Int
        @Synchronized get() = items.size

    @Synchronized
    fun add(obj: JSONObject): Entry {
        val id = nextId++
        obj.put("id", id).put("src", sourceId)
        val entry = Entry(id, obj.toString())
        items.addLast(entry)
        prefs.edit().putLong("nextId", nextId).apply()
        if (items.size > MAX_ITEMS) {
            while (items.size > MAX_ITEMS) items.removeFirst()
            rewrite()
        } else {
            file.appendText(entry.line + "\n")
        }
        return entry
    }

    @Synchronized
    fun ack(upTo: Long) {
        var changed = false
        while (items.isNotEmpty() && items.first().id <= upTo) {
            items.removeFirst(); changed = true
        }
        if (changed) rewrite()
    }

    @Synchronized
    fun snapshot(): List<Entry> = items.toList()

    private fun rewrite() {
        val tmp = File(file.parentFile, "outbox.tmp")
        tmp.writeText(items.joinToString(separator = "") { it.line + "\n" })
        tmp.renameTo(file)
    }

    companion object { const val MAX_ITEMS = 20_000 }
}
