package ch.ilyas.iptvtv.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.security.MessageDigest

/**
 * Chargeur d'images léger : cache mémoire + cache disque, réduction de taille
 * à la volée (économise la mémoire des box TV), annulation pour les vues recyclées.
 */
object Images {
    private lateinit var diskDir: File

    private val memory = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 8).coerceAtMost(48L * 1024 * 1024).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** Images en échec, réessayées après 5 minutes (une coupure passagère ne les bloque pas). */
    private val failedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun recentlyFailed(url: String): Boolean {
        val t = failedAt[url] ?: return false
        if (System.currentTimeMillis() - t > 5 * 60_000L) { failedAt.remove(url); return false }
        return true
    }

    fun init(context: Context) {
        diskDir = File(context.cacheDir, "img").apply { mkdirs() }
        trimDisk()
    }

    /**
     * Affiche [url] dans [view]. [maxPx] limite la plus grande dimension décodée.
     * [placeholder] : ressource affichée en attendant ou en cas d'échec (0 = vide).
     */
    fun load(view: ImageView, url: String?, maxPx: Int, placeholder: Int = 0) {
        val key = url?.let { "$it#$maxPx" }
        view.tag = key
        if (url == null || key == null || recentlyFailed(url)) {
            if (placeholder != 0) view.setImageResource(placeholder) else view.setImageDrawable(null)
            return
        }
        memory.get(key)?.let { view.setImageBitmap(it); return }
        if (placeholder != 0) view.setImageResource(placeholder) else view.setImageDrawable(null)
        Async.images.execute {
            if (view.tag != key) return@execute // vue déjà réutilisée
            val bmp = fetch(url, maxPx)
            if (bmp != null) memory.put(key, bmp) else failedAt[url] = System.currentTimeMillis()
            Async.main.post {
                if (view.tag == key && bmp != null) view.setImageBitmap(bmp)
            }
        }
    }

    /** Précharge une image (ex. affiche suivante) sans vue associée. */
    fun prefetch(url: String?, maxPx: Int) {
        if (url == null || recentlyFailed(url)) return
        val key = "$url#$maxPx"
        if (memory.get(key) != null) return
        Async.images.execute { fetch(url, maxPx)?.let { memory.put(key, it) } }
    }

    private fun fetch(url: String, maxPx: Int): Bitmap? {
        val file = File(diskDir, hash(url))
        val bytes: ByteArray = try {
            if (file.exists()) {
                file.setLastModified(System.currentTimeMillis())
                file.readBytes()
            } else {
                val b = Net.getBytes(url, attempts = 2, timeoutMs = 10_000)
                try {
                    val tmp = File(file.path + ".tmp")
                    tmp.writeBytes(b)
                    tmp.renameTo(file)
                } catch (e: Exception) { }
                b
            }
        } catch (e: Exception) {
            return null
        }
        return decode(bytes, maxPx)
    }

    private fun decode(bytes: ByteArray, maxPx: Int): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null else {
            var sample = 1
            val largest = maxOf(bounds.outWidth, bounds.outHeight)
            while (largest / (sample * 2) >= maxPx) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            })
        }
    } catch (e: OutOfMemoryError) {
        memory.evictAll()
        null
    } catch (e: Exception) {
        null
    }

    private fun hash(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Garde le cache disque sous ~150 Mo (les plus anciens fichiers partent en premier). */
    private fun trimDisk() {
        Async.images.execute {
            val files = diskDir.listFiles() ?: return@execute
            var total = files.sumOf { it.length() }
            val limit = 150L * 1024 * 1024
            if (total <= limit) return@execute
            files.sortedBy { it.lastModified() }.forEach {
                if (total <= limit * 0.8) return@execute
                total -= it.length()
                it.delete()
            }
        }
    }

    fun clearMemory() = memory.evictAll()
}
