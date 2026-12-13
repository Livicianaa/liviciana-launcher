package me.liviciana.launcher

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.os.Looper
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

object WallpaperSync {

    private const val PREFS_NAME = "wallpaper_sync"
    private const val KEY_SIGNATURE = "signature"
    private const val VERSION_TAG = "v4"
    private const val BACKDROP_FILE = "wallpaper_blur.jpg"
    private val lock = Any()
    private val backdropCacheLock = Any()

    @Volatile
    private var cachedBackdrop: Bitmap? = null

    @Volatile
    private var cachedBackdropStamp: Long = 0L

    fun loadBackdrop(context: Context): Bitmap? {
        val file = backdropFile(context.applicationContext)
        if (!file.isFile || file.length() <= 0L) return null
        val stamp = file.lastModified() xor (file.length() shl 16)
        synchronized(backdropCacheLock) {
            val current = cachedBackdrop
            if (current != null && !current.isRecycled && cachedBackdropStamp == stamp) {
                return current
            }
            val decoded = try {
                BitmapFactory.decodeFile(file.absolutePath)
            } catch (_: Throwable) {
                null
            } ?: return null
            cachedBackdrop = decoded
            cachedBackdropStamp = stamp
            return decoded
        }
    }

    private fun backdropFile(appContext: Context): File = File(appContext.filesDir, BACKDROP_FILE)

    private fun saveBackdrop(appContext: Context, bitmap: Bitmap) {
        val target = backdropFile(appContext)
        val tmp = File(appContext.filesDir, "$BACKDROP_FILE.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                out.flush()
            }
            if (tmp.isFile && tmp.length() > 0L) {
                if (target.exists()) target.delete()
                tmp.renameTo(target)
                synchronized(backdropCacheLock) {
                    cachedBackdropStamp = 0L
                }
            }
        } catch (_: Throwable) {
            try {
                if (tmp.exists()) tmp.delete()
            } catch (_: Throwable) {
            }
        }
    }

    fun syncIfNeeded(context: Context, videoPath: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) return
        synchronized(lock) {
            var frame: Bitmap? = null
            var tiny: Bitmap? = null
            var mid: Bitmap? = null
            var result: Bitmap? = null
            try {
                val file = File(videoPath)
                if (!file.isFile || file.length() <= 0L) return

                val signature = "$videoPath|${file.length()}|${file.lastModified()}|$VERSION_TAG"
                val appContext = context.applicationContext
                val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val wallpaperSynced = prefs.getString(KEY_SIGNATURE, null) == signature
                val backdropReady = backdropFile(appContext).let { it.isFile && it.length() > 0L }
                if (wallpaperSynced && backdropReady) return

                val dm = appContext.resources.displayMetrics
                val targetW = dm.widthPixels
                val targetH = dm.heightPixels
                if (targetW <= 0 || targetH <= 0) return

                val retriever = MediaMetadataRetriever()
                val rawFrame = try {
                    retriever.setDataSource(videoPath)
                    retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } finally {
                    try {
                        retriever.release()
                    } catch (_: Throwable) {
                    }
                } ?: return
                frame = rawFrame

                val src = if (rawFrame.config == Bitmap.Config.HARDWARE) {
                    val copy = rawFrame.copy(Bitmap.Config.ARGB_8888, false)
                    rawFrame.recycle()
                    frame = copy
                    copy ?: return
                } else {
                    rawFrame
                }

                val srcW = src.width
                val srcH = src.height
                if (srcW <= 0 || srcH <= 0) return

                val srcRatio = srcW.toFloat() / srcH.toFloat()
                val dstRatio = targetW.toFloat() / targetH.toFloat()
                val cropRect = if (srcRatio > dstRatio) {
                    val cropW = (srcH * dstRatio).roundToInt().coerceIn(1, srcW)
                    val cropX = (srcW - cropW) / 2
                    Rect(cropX, 0, cropX + cropW, srcH)
                } else {
                    val cropH = (srcW / dstRatio).roundToInt().coerceIn(1, srcH)
                    val cropY = (srcH - cropH) / 2
                    Rect(0, cropY, srcW, cropY + cropH)
                }

                val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG)

                val smallW = (targetW / 4).coerceAtLeast(1)
                val smallH = (targetH / 4).coerceAtLeast(1)
                val smallBmp = Bitmap.createBitmap(smallW, smallH, Bitmap.Config.ARGB_8888)
                mid = smallBmp
                Canvas(smallBmp).drawBitmap(src, cropRect, Rect(0, 0, smallW, smallH), filterPaint)
                src.recycle()
                frame = null
                boxBlur(smallBmp, 7, 3)
                saveBackdrop(appContext, smallBmp)

                if (!wallpaperSynced) {
                    val resultBmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                    result = resultBmp
                    val canvas = Canvas(resultBmp)
                    canvas.drawBitmap(smallBmp, null, Rect(0, 0, targetW, targetH), filterPaint)
                    smallBmp.recycle()
                    mid = null

                    canvas.drawColor(Color.argb(60, 0, 0, 0))

                    WallpaperManager.getInstance(appContext)
                        .setBitmap(resultBmp, null, true, WallpaperManager.FLAG_SYSTEM)

                    prefs.edit().putString(KEY_SIGNATURE, signature).apply()
                } else {
                    smallBmp.recycle()
                    mid = null
                }
            } catch (_: Throwable) {
            } finally {
                frame?.takeIf { !it.isRecycled }?.recycle()
                tiny?.takeIf { !it.isRecycled }?.recycle()
                mid?.takeIf { !it.isRecycled }?.recycle()
                result?.takeIf { !it.isRecycled }?.recycle()
            }
        }
    }

    private fun boxBlur(bmp: Bitmap, radius: Int, passes: Int) {
        val w = bmp.width
        val h = bmp.height
        var src = IntArray(w * h)
        var dst = IntArray(w * h)
        bmp.getPixels(src, 0, w, 0, 0, w, h)
        repeat(passes) {
            blurLine(src, dst, w, h, radius, true)
            blurLine(dst, src, w, h, radius, false)
        }
        bmp.setPixels(src, 0, w, 0, 0, w, h)
    }

    private fun blurLine(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val outer = if (horizontal) h else w
        val len = if (horizontal) w else h
        val div = 2 * r + 1
        for (o in 0 until outer) {
            var sr = 0
            var sg = 0
            var sb = 0
            for (k in -r..r) {
                val c = src[idx(o, k.coerceIn(0, len - 1), w, horizontal)]
                sr += (c shr 16) and 0xFF
                sg += (c shr 8) and 0xFF
                sb += c and 0xFF
            }
            for (i in 0 until len) {
                dst[idx(o, i, w, horizontal)] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val add = src[idx(o, (i + r + 1).coerceAtMost(len - 1), w, horizontal)]
                val rem = src[idx(o, (i - r).coerceAtLeast(0), w, horizontal)]
                sr += ((add shr 16) and 0xFF) - ((rem shr 16) and 0xFF)
                sg += ((add shr 8) and 0xFF) - ((rem shr 8) and 0xFF)
                sb += (add and 0xFF) - (rem and 0xFF)
            }
        }
    }

    private fun idx(o: Int, i: Int, w: Int, horizontal: Boolean): Int = if (horizontal) o * w + i else i * w + o
}
