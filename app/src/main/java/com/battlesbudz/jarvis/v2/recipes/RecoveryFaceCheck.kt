package com.battlesbudz.jarvis.v2.recipes

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import android.media.FaceDetector
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PhotoFaceResult(val name: String, val faces: Int, val maxConfidence: Float?)

data class FaceCheckSummary(
    val status: String,
    val detector: String,
    val perPhoto: List<PhotoFaceResult>,
) {
    val totalFaces: Int get() = perPhoto.sumOf { it.faces }

    val bestPhoto: String?
        get() = perPhoto.filter { it.faces > 0 }
            .maxWithOrNull(compareBy<PhotoFaceResult> { it.faces }.thenBy { it.maxConfidence ?: Float.NEGATIVE_INFINITY })
            ?.name

    fun toJson(): JSONObject = JSONObject()
        .put("status", status)
        .put("detector", detector)
        .put("faces_found", totalFaces)
        .put("best_photo", bestPhoto ?: JSONObject.NULL)
        .put("per_photo", JSONArray().apply {
            perPhoto.forEach { photo ->
                put(JSONObject()
                    .put("name", photo.name)
                    .put("faces", photo.faces)
                    .put("max_confidence", photo.maxConfidence ?: JSONObject.NULL))
            }
        })
}

fun summarizeFaceCheck(perPhoto: List<PhotoFaceResult>, processedCount: Int): FaceCheckSummary {
    val status = when {
        perPhoto.isEmpty() -> "no_photos"
        processedCount <= 0 -> "error"
        else -> "checked"
    }
    return FaceCheckSummary(status, "android_media_face_detector", perPhoto)
}

/** Detection is count-only and works best on roughly frontal faces; it does not identify anyone. */
fun checkBurstPhotos(dir: File, photoNames: List<String>): FaceCheckSummary {
    val results = mutableListOf<PhotoFaceResult>()
    var processedCount = 0
    for (name in photoNames) {
        try {
            val file = File(dir, name)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IllegalArgumentException("invalid_photo")

            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 800) sample *= 2
            val decoded = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: throw IllegalArgumentException("photo_decode_failed")
            var oriented: Bitmap? = null
            var rgb: Bitmap? = null
            try {
                val orientation = ExifInterface(file.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                val degrees = when (orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
                oriented = if (degrees == 0f) decoded else {
                    val matrix = Matrix().apply { postRotate(degrees) }
                    Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                }

                val source = oriented ?: decoded
                val evenWidth = (source.width - (source.width % 2)).coerceAtLeast(2)
                val scale = minOf(1f, 800f / maxOf(source.width, source.height))
                val targetWidth = (evenWidth * scale).toInt().coerceAtLeast(2).let { it - (it % 2) }
                val targetHeight = (source.height * scale).toInt().coerceAtLeast(1)
                rgb = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.RGB_565)
                Canvas(rgb!!).drawBitmap(source, null, Rect(0, 0, targetWidth, targetHeight), Paint(Paint.FILTER_BITMAP_FLAG))

                val faces = arrayOfNulls<FaceDetector.Face>(5)
                val found = FaceDetector(targetWidth, targetHeight, faces.size).findFaces(rgb!!, faces)
                val confidences = faces.take(found).mapNotNull { it?.confidence() }
                val qualifying = confidences.count { it >= 0.4f }
                val maxConfidence = confidences.maxOrNull()
                results += PhotoFaceResult(name, qualifying, maxConfidence)
                processedCount++
            } finally {
                if (rgb !== decoded && rgb !== oriented) rgb?.recycle()
                if (oriented !== decoded) oriented?.recycle()
                decoded.recycle()
            }
        } catch (_: Throwable) {
            results += PhotoFaceResult(name, 0, null)
        }
    }
    return summarizeFaceCheck(results, processedCount)
}
