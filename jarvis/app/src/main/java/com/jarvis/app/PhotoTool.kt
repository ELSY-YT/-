package com.jarvis.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale

/** 6.8: the «Фото» card: EXIF read offline, and a copy without metadata so the photo can be sent safely. The original is never changed. */
object PhotoTool {
    @Volatile var current: Uri? = null
    @Volatile var cleanUri: Uri? = null
    @Volatile var last: JSONObject? = null
    private const val MAX = 60L * 1024 * 1024

    private fun bytes(ctx: Context, uri: Uri): ByteArray? = ctx.contentResolver.openInputStream(uri)?.use { inp ->
        val out = ByteArrayOutputStream(); val buf = ByteArray(65536); var total = 0L
        while (true) { val n = inp.read(buf); if (n < 0) break; total += n; if (total > MAX) return null; out.write(buf, 0, n) }
        out.toByteArray()
    }

    private fun name(ctx: Context, uri: Uri): String = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: "фото"

    /** Everything shown on the card, read from the file itself. */
    fun analyze(ctx: Context, uri: Uri): JSONObject {
        current = uri; cleanUri = null
        val b = bytes(ctx, uri) ?: return JSONObject().put("error", "Файл не открылся или больше 60 МБ.").also { last = it }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        val ex = runCatching { ExifInterface(ByteArrayInputStream(b)) }.getOrNull()
        fun a(t: String) = ex?.getAttribute(t)?.trim()?.takeIf { it.isNotEmpty() }?.take(120) ?: ""
        val date = PhotoMeta.exifDate(a(ExifInterface.TAG_DATETIME_ORIGINAL).ifEmpty { a(ExifInterface.TAG_DATETIME) })
        val make = a(ExifInterface.TAG_MAKE); val model = a(ExifInterface.TAG_MODEL)
        val camera = if (model.startsWith(make, true)) model else listOf(make, model).filter { it.isNotEmpty() }.joinToString(" ")
        val ll = runCatching { ex?.latLong }.getOrNull()
        val gps = ll?.let { JSONObject().put("lat", "%.6f".format(Locale.US, it[0])).put("lon", "%.6f".format(Locale.US, it[1])) }
        val rows = JSONObject()
        fun put(k: String, v: String) { if (v.isNotEmpty()) rows.put(k, v) }
        put("Дата съёмки", date)
        put("Часовой пояс", a(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
        put("Камера", camera)
        put("Объектив", a(ExifInterface.TAG_LENS_MODEL))
        put("Программа", a(ExifInterface.TAG_SOFTWARE))
        put("Фокусное расстояние", a(ExifInterface.TAG_FOCAL_LENGTH).let { f -> if (f.contains('/')) runCatching { val (x, y) = f.split('/'); "%.1f мм".format(Locale.US, x.toDouble() / y.toDouble()) }.getOrDefault(f) else f })
        put("ISO", a(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY))
        put("Автор", a(ExifInterface.TAG_ARTIST))
        put("Описание", a(ExifInterface.TAG_IMAGE_DESCRIPTION))
        put("Высота GPS", a(ExifInterface.TAG_GPS_ALTITUDE).let { v -> if (v.contains('/')) runCatching { val (x, y) = v.split('/'); "%.0f м".format(Locale.US, x.toDouble() / y.toDouble()) }.getOrDefault("") else v })
        val res = JSONObject().put("name", name(ctx, uri)).put("w", o.outWidth).put("h", o.outHeight).put("mime", o.outMimeType ?: "")
            .put("kb", b.size / 1024).put("rows", rows).put("date", date).put("camera", camera)
            .put("gps", gps ?: JSONObject.NULL)
            .put("gpsNote", if (gps == null) "Геометки нет. Android может скрывать её от приложений: в самом файле она могла остаться, поэтому перед отправкой лучше сделать чистую копию." else "")
            .put("hasMeta", PhotoMeta.hasMeta(b) || rows.length() > 0 || gps != null)
            .put("face", PhotoMeta.FACE_NOTE).put("checklist", org.json.JSONArray(PhotoMeta.GEO_CHECKLIST))
            .put("canSave", Build.VERSION.SDK_INT >= 29)
        last = res
        return res
    }

    /** The picture without EXIF/GPS/XMP: a JPEG keeps its pixels as they are; a turned or non-JPEG picture is drawn again. */
    fun cleanBytes(ctx: Context, uri: Uri): ByteArray? {
        val b = bytes(ctx, uri) ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        val orient = runCatching { ExifInterface(ByteArrayInputStream(b)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        if (o.outMimeType == "image/jpeg" && (orient == ExifInterface.ORIENTATION_NORMAL || orient == ExifInterface.ORIENTATION_UNDEFINED))
            PhotoMeta.stripJpeg(b)?.let { if (!PhotoMeta.hasMeta(it)) return it }
        // draw again: no metadata survives Bitmap.compress
        var sample = 1
        while (o.outWidth / sample * (o.outHeight / sample) > 24_000_000) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val m = Matrix()
        when (orient) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
        }
        val out = if (m.isIdentity) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also { if (it !== bmp) bmp.recycle() }
        val bo = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, 95, bo)
        out.recycle()
        return bo.toByteArray()
    }

    fun cleanName(): String = "jarvis_clean_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date()) + ".jpg"

    /** Android 10+: a new picture in Pictures/Jarvis, no permission needed. Returns its uri or null. */
    fun saveClean(ctx: Context, data: ByteArray): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val cv = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, cleanName())
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Jarvis")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val r = ctx.contentResolver
        val uri = r.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        return try {
            r.openOutputStream(uri)?.use { it.write(data) } ?: throw IllegalStateException("no stream")
            r.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            cleanUri = uri; uri
        } catch (e: Exception) { runCatching { r.delete(uri, null, null) }; null }
    }

    /** Re-reads the saved copy: true when it has no GPS and no camera fields. */
    fun verify(ctx: Context, uri: Uri): Boolean = runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { ExifInterface(it) }?.let { ex ->
            ex.latLong == null && ex.getAttribute(ExifInterface.TAG_MAKE) == null && ex.getAttribute(ExifInterface.TAG_MODEL) == null
        } ?: false
    }.getOrDefault(false)
}
