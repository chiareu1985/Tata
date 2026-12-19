package com.stemo.app

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Thin HTTP client for a Stemo server (the FastAPI backend with the AI engine). */
class StemoClient(baseUrl: String) {
    private val base = baseUrl.trim().trimEnd('/')
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(10, TimeUnit.MINUTES)
        .callTimeout(15, TimeUnit.MINUTES)
        .build()

    data class Status(
        val status: String,
        val progress: Float,
        val message: String,
        val stems: List<String>,
        val engine: String,
        val error: String?,
        val ext: String,
    )

    fun health(): Boolean = try {
        http.newCall(Request.Builder().url("$base/api/health").get().build())
            .execute().use { it.isSuccessful }
    } catch (e: Exception) {
        false
    }

    fun createJob(fileName: String, bytes: ByteArray, mime: String, engine: String = "auto"): String {
        val media = (mime.ifBlank { "application/octet-stream" }).toMediaTypeOrNull()
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("engine", engine)
            .addFormDataPart("file", fileName, bytes.toRequestBody(media))
            .build()
        val req = Request.Builder().url("$base/api/jobs").post(body).build()
        http.newCall(req).execute().use { r ->
            val txt = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw RuntimeException("Server ${r.code}: ${shorten(txt)}")
            return JSONObject(txt).getString("id")
        }
    }

    fun status(id: String): Status {
        val req = Request.Builder().url("$base/api/jobs/$id").get().build()
        http.newCall(req).execute().use { r ->
            val txt = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw RuntimeException("Server ${r.code}")
            val j = JSONObject(txt)
            val stems = ArrayList<String>()
            j.optJSONArray("stems")?.let { arr ->
                for (i in 0 until arr.length()) stems.add(arr.getString(i))
            }
            return Status(
                status = j.optString("status", "error"),
                progress = j.optDouble("progress", 0.0).toFloat(),
                message = j.optString("message", ""),
                stems = stems,
                engine = j.optString("engine_used", ""),
                error = if (j.isNull("error")) null else j.optString("error"),
                ext = j.optString("ext", "mp3"),
            )
        }
    }

    fun download(id: String, stem: String, dest: File) {
        val req = Request.Builder().url("$base/api/jobs/$id/stems/$stem").get().build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw RuntimeException("Download of $stem failed (${r.code})")
            dest.outputStream().use { out -> r.body!!.byteStream().copyTo(out) }
        }
    }

    private fun shorten(s: String) = if (s.length > 200) s.substring(0, 200) else s
}
