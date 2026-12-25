package com.watchbridge.wear

import android.Manifest
import android.content.ContentProviderOperation
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Receives the iPhone's contacts (name + phone numbers) over the bridge and stores them
 * in the watch's own contacts database, so the built-in Phone app shows caller names and
 * can call them. Entries are tagged so each sync replaces exactly the previous one and
 * never touches other contacts.
 *
 * Wire format (iPhone → watch, one per write):
 *   {"cmd":"contacts","h":"<hash>","i":<chunk index>,"n":<chunk count>,"c":[["Name","+91…",…],…]}
 */
class ContactsSync(private val context: Context, private val onApplied: () -> Unit) {
    private val prefs = context.getSharedPreferences("contacts", Context.MODE_PRIVATE)
    private val executor = Executors.newSingleThreadExecutor()
    private var receivingHash: String? = null
    private var expected = 0
    private val parts = HashMap<Int, JSONArray>()

    /** Fingerprint of the contact list currently stored on the watch ("" = none). */
    val storedHash: String get() = prefs.getString("hash", "").orEmpty()
    val storedCount: Int get() = prefs.getInt("count", 0)

    fun hasPermission() = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS).all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    @Synchronized
    fun onChunk(cmd: JSONObject) {
        val h = cmd.optString("h")
        val n = cmd.optInt("n")
        if (h.isEmpty() || n <= 0) return
        if (h != receivingHash) {          // a new sync started
            receivingHash = h
            expected = n
            parts.clear()
            BridgeState.update { it.copy(contactsStatus = "Receiving contacts…") }
        }
        parts[cmd.optInt("i")] = cmd.optJSONArray("c") ?: JSONArray()
        if (parts.size < expected) return

        val rows = (0 until expected).flatMap { i ->
            val arr = parts[i] ?: return
            (0 until arr.length()).map { arr.getJSONArray(it) }
        }
        parts.clear()
        receivingHash = null
        executor.execute { apply(h, rows) }
    }

    private fun apply(hash: String, rows: List<JSONArray>) {
        if (!hasPermission()) {
            BridgeState.update { it.copy(contactsStatus = "Allow contacts on the watch") }
            return
        }
        try {
            val cr = context.contentResolver
            val rawUri = syncAdapter(RawContacts.CONTENT_URI)
            val dataUri = syncAdapter(Data.CONTENT_URI)

            // Remove the previous sync (hard delete, only our own entries).
            runCatching { cr.delete(rawUri, "${RawContacts.SYNC1}=?", arrayOf(TAG)) }
                .onFailure { cr.delete(RawContacts.CONTENT_URI, "${RawContacts.SYNC1}=?", arrayOf(TAG)) }

            val ops = ArrayList<ContentProviderOperation>()
            for (row in rows) {
                val name = row.optString(0)
                if (name.isBlank() || row.length() < 2) continue
                val back = ops.size
                ops += ContentProviderOperation.newInsert(rawUri)
                    .withValue(RawContacts.ACCOUNT_TYPE, null)
                    .withValue(RawContacts.ACCOUNT_NAME, null)
                    .withValue(RawContacts.SYNC1, TAG)
                    .build()
                ops += ContentProviderOperation.newInsert(dataUri)
                    .withValueBackReference(Data.RAW_CONTACT_ID, back)
                    .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(StructuredName.DISPLAY_NAME, name)
                    .build()
                for (k in 1 until row.length()) {
                    ops += ContentProviderOperation.newInsert(dataUri)
                        .withValueBackReference(Data.RAW_CONTACT_ID, back)
                        .withValue(Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                        .withValue(Phone.NUMBER, row.optString(k))
                        .withValue(Phone.TYPE, Phone.TYPE_MOBILE)
                        .build()
                }
                if (ops.size >= 400) { cr.applyBatch(ContactsContract.AUTHORITY, ops); ops.clear() }
            }
            if (ops.isNotEmpty()) cr.applyBatch(ContactsContract.AUTHORITY, ops)

            prefs.edit().putString("hash", hash).putInt("count", rows.size).apply()
            Log.i(TAG, "stored ${rows.size} contacts")
            BridgeState.update { it.copy(contactsStatus = "${rows.size} contacts from iPhone") }
            onApplied()
        } catch (e: Exception) {
            Log.e(TAG, "contact sync failed", e)
            BridgeState.update { it.copy(contactsStatus = "Contact sync failed: ${e.message}") }
        }
    }

    private fun syncAdapter(uri: Uri) =
        uri.buildUpon().appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true").build()

    private companion object { const val TAG = "watchbridge" }
}
