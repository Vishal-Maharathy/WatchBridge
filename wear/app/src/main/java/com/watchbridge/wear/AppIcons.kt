package com.watchbridge.wear

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Icons for iPhone apps. iOS doesn't send icons over Bluetooth, so the official
 * icon is looked up once per app from Apple's public App Store lookup service
 * (only the app's bundle id is sent, never notification content) and cached on
 * disk. Until then — or for apps not in the App Store — a lettered avatar is used.
 */
class AppIcons(private val context: Context) {
    private val dir = File(context.filesDir, "icons").apply { mkdirs() }
    private val memory = LruCache<String, Bitmap>(48)
    private val fetching = HashSet<String>()
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** The real icon if it's already cached, else null. */
    fun cached(bundleId: String): Bitmap? {
        if (bundleId.isBlank()) return null
        memory.get(bundleId)?.let { return it }
        val f = file(bundleId, "png")
        if (!f.exists()) return null
        return BitmapFactory.decodeFile(f.path)?.also { memory.put(bundleId, it) }
    }

    /** Fetch the real icon in the background; [onLoaded] runs on the main thread. */
    fun fetch(bundleId: String, onLoaded: (Bitmap) -> Unit) {
        if (bundleId.isBlank()) return
        val miss = file(bundleId, "miss")
        if (miss.exists() && System.currentTimeMillis() - miss.lastModified() < MISS_TTL_MS) return
        synchronized(fetching) { if (!fetching.add(bundleId)) return }
        executor.execute {
            try {
                val bmp = withNetwork { net -> lookup(bundleId, net) }
                if (bmp != null) {
                    file(bundleId, "png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    memory.put(bundleId, bmp)
                    main.post { onLoaded(bmp) }
                } else {
                    miss.writeText("")   // not in the App Store (e.g. built-in apps); retry in a week
                }
            } catch (e: Exception) {
                Log.w(TAG, "icon fetch failed for $bundleId: ${e.message}")   // offline: retry next notification
            } finally {
                synchronized(fetching) { fetching.remove(bundleId) }
            }
        }
    }

    /** Colored circle with the app's first letter. */
    fun letter(appName: String, key: String): Bitmap {
        val size = SIZE
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PALETTE[Math.floorMod(key.hashCode(), PALETTE.size)] }
        c.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.apply {
            color = Color.WHITE
            textSize = size * 0.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val ch = appName.trim().firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"
        c.drawText(ch, size / 2f, size / 2f - (paint.descent() + paint.ascent()) / 2, paint)
        return bmp
    }

    private fun lookup(bundleId: String, net: Network?): Bitmap? {
        val countries = listOf(Locale.getDefault().country.lowercase(), "us").filter { it.isNotBlank() }.distinct()
        for (country in countries) {
            val q = URLEncoder.encode(bundleId, "UTF-8")
            val json = JSONObject(String(get("https://itunes.apple.com/lookup?bundleId=$q&country=$country", net)))
            val results = json.optJSONArray("results") ?: continue
            if (results.length() == 0) continue
            val r = results.getJSONObject(0)
            val art = r.optString("artworkUrl100").ifBlank { r.optString("artworkUrl60") }
            if (art.isBlank()) continue
            val raw = get(art, net)
            return BitmapFactory.decodeByteArray(raw, 0, raw.size)?.let(::round)
        }
        return null
    }

    private fun get(url: String, net: Network?): ByteArray {
        val u = URL(url)
        val conn = (net?.openConnection(u) ?: u.openConnection()) as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        return try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    /** Wear OS often keeps Wi-Fi off; requesting a network brings it up for the download. */
    private fun <T> withNetwork(block: (Network?) -> T): T {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val active = cm.activeNetwork
        if (active != null && cm.getNetworkCapabilities(active)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        ) return block(active)

        val latch = CountDownLatch(1)
        var network: Network? = null
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { network = n; latch.countDown() }
        }
        cm.requestNetwork(
            NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb,
        )
        return try {
            latch.await(20, TimeUnit.SECONDS)
            block(network ?: error("no network"))
        } finally {
            cm.unregisterNetworkCallback(cb)
        }
    }

    private fun round(src: Bitmap): Bitmap {
        val scaled = Bitmap.createScaledBitmap(src, SIZE, SIZE, true)
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        Canvas(out).drawCircle(SIZE / 2f, SIZE / 2f, SIZE / 2f, paint)
        return out
    }

    private fun file(bundleId: String, ext: String) =
        File(dir, bundleId.replace(Regex("[^A-Za-z0-9._-]"), "_") + "." + ext)

    private companion object {
        const val TAG = "WB-Icons"
        const val SIZE = 96
        const val MISS_TTL_MS = 7 * 24 * 3600_000L
        val PALETTE = intArrayOf(
            0xFF1E88E5.toInt(), 0xFF43A047.toInt(), 0xFFE53935.toInt(), 0xFF8E24AA.toInt(),
            0xFFFB8C00.toInt(), 0xFF00897B.toInt(), 0xFF3949AB.toInt(), 0xFFD81B60.toInt(),
        )
    }
}
