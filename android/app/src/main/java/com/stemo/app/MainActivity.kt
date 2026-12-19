package com.stemo.app

import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private var pickedUri: Uri? = null
    private var pickedName: String = "audio"
    private var player: MediaPlayer? = null

    private lateinit var btnPick: MaterialButton
    private lateinit var btnGo: MaterialButton
    private lateinit var txtFile: TextView
    private lateinit var txtStatus: TextView
    private lateinit var progress: ProgressBar
    private lateinit var stemsBox: LinearLayout

    private val scope = CoroutineScope(Dispatchers.Main)

    private val stemColors = mapOf(
        "vocals" to 0xFF6EA8FE.toInt(),
        "drums" to 0xFFFF8FAB.toInt(),
        "bass" to 0xFFFFD166.toInt(),
        "other" to 0xFF36D399.toInt(),
    )

    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pickedUri = uri
            pickedName = queryName(uri)
            txtFile.text = pickedName
            btnGo.isEnabled = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnPick = findViewById(R.id.btnPick)
        btnGo = findViewById(R.id.btnGo)
        txtFile = findViewById(R.id.txtFile)
        txtStatus = findViewById(R.id.txtStatus)
        progress = findViewById(R.id.progress)
        stemsBox = findViewById(R.id.stemsBox)

        btnPick.setOnClickListener {
            pick.launch(arrayOf("audio/*", "video/*"))
        }
        btnGo.setOnClickListener { startSeparation() }
    }

    private fun startSeparation() {
        val uri = pickedUri ?: return
        stopPlayer()
        stemsBox.removeAllViews()
        btnGo.isEnabled = false
        btnPick.isEnabled = false
        progress.visibility = View.VISIBLE
        txtStatus.visibility = View.VISIBLE
        setStatus(0f, "Decoding audio…")

        scope.launch {
            try {
                val result = withContext(Dispatchers.Default) { separate(uri) }
                showResults(result)
            } catch (e: Throwable) {
                setStatus(0f, "Error: ${e.message}")
                Toast.makeText(this@MainActivity, "Failed: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                progress.visibility = View.GONE
                btnGo.isEnabled = true
                btnPick.isEnabled = true
            }
        }
    }

    private suspend fun separate(uri: Uri): List<File> {
        // Load + decimate inside a helper so the full-resolution PCM becomes
        // garbage-collectable before the heavy processing starts.
        val (left0, right0, sr) = loadDecimated(uri)
        var left = left0
        var right = right0

        val maxFrames = sr * 6 * 60 // 6-minute cap at the working rate
        if (left.size > maxFrames) {
            left = left.copyOf(maxFrames)
            right = right.copyOf(maxFrames)
        }

        val dsp = Dsp(sr)
        val prog = Dsp.Progress { frac, msg -> post(frac, msg) }

        val dir = File(getExternalFilesDir(null), "stems")
        if (dir.exists()) dir.listFiles()?.forEach { it.delete() } else dir.mkdirs()
        val tmp = File(cacheDir, "stemtmp")
        if (tmp.exists()) tmp.listFiles()?.forEach { it.delete() } else tmp.mkdirs()

        // Process each channel in turn, streaming every stem straight to disk so we
        // never hold all four stems of both channels in memory at once.
        dsp.separateChannel(left, 0.05f, 0.45f, prog) { name, data ->
            AudioIo.writeMonoRaw(File(tmp, "L_$name.raw"), data)
        }
        @Suppress("UNUSED_VALUE") run { left = FloatArray(0) }

        dsp.separateChannel(right, 0.50f, 0.45f, prog) { name, data ->
            AudioIo.writeMonoRaw(File(tmp, "R_$name.raw"), data)
        }
        @Suppress("UNUSED_VALUE") run { right = FloatArray(0) }

        withContext(Dispatchers.Main) { setStatus(0.96f, "Saving stems…") }

        val base = pickedName.substringBeforeLast('.').ifEmpty { "audio" }.take(40)
        val files = ArrayList<File>()
        for (name in dsp.stemNames) {
            val lf = File(tmp, "L_$name.raw")
            val rf = File(tmp, "R_$name.raw")
            val l = AudioIo.readMonoRaw(lf)
            val r = AudioIo.readMonoRaw(rf)
            val f = File(dir, "${base}_$name.wav")
            AudioIo.writeWav(f, l, r, sr)
            files.add(f)
            lf.delete(); rf.delete()
        }
        tmp.delete()
        return files
    }

    private data class Loaded(val left: FloatArray, val right: FloatArray, val sr: Int)

    private fun loadDecimated(uri: Uri): Loaded {
        val pcm = AudioIo.decode(this, uri)
        var sr = pcm.sampleRate
        var left = pcm.left
        var right = pcm.right
        while (sr >= 40000) {
            left = AudioIo.decimate2(left)
            right = AudioIo.decimate2(right)
            sr /= 2
        }
        return Loaded(left, right, sr)
    }

    private fun post(frac: Float, msg: String) {
        runOnUiThread { setStatus(frac, msg) }
    }

    private fun setStatus(frac: Float, msg: String) {
        progress.progress = (frac * 100).toInt()
        txtStatus.text = msg
    }

    private fun showResults(files: List<File>) {
        setStatus(1f, "Done — ${files.size} stems ready")
        for (f in files) {
            val name = f.name.substringAfterLast('_').substringBeforeLast('.')
            stemsBox.addView(buildStemRow(name, f))
        }
    }

    private fun buildStemRow(name: String, file: File): View {
        val ctx = this
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(0xFF151922.toInt())
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            lp.setMargins(0, 0, 0, dp(10))
            layoutParams = lp
        }

        val dot = View(ctx).apply {
            setBackgroundColor(stemColors[name] ?: 0xFF888888.toInt())
            layoutParams = LinearLayout.LayoutParams(dp(12), dp(12)).also { it.marginEnd = dp(12) }
        }
        val label = TextView(ctx).apply {
            text = name.replaceFirstChar { it.uppercase() }
            setTextColor(0xFFE8ECF4.toInt())
            textSize = 16f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val playBtn = MaterialButton(ctx).apply {
            text = "Play"
            textSize = 12f
            setOnClickListener { play(file, this) }
        }
        val shareBtn = MaterialButton(ctx).apply {
            text = "Share"
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.marginStart = dp(8) }
            setOnClickListener { share(file) }
        }

        row.addView(dot); row.addView(label); row.addView(playBtn); row.addView(shareBtn)
        return row
    }

    private fun play(file: File, btn: MaterialButton) {
        if (player?.isPlaying == true) {
            stopPlayer()
            btn.text = "Play"
            return
        }
        stopPlayer()
        player = MediaPlayer().apply {
            setDataSource(file.absolutePath)
            setOnCompletionListener { btn.text = "Play"; stopPlayer() }
            prepare()
            start()
        }
        btn.text = "Stop"
    }

    private fun stopPlayer() {
        player?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        player = null
    }

    private fun share(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/wav"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share ${file.name}"))
    }

    private fun queryName(uri: Uri): String {
        var name = "audio"
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx)
        }
        return name
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        super.onDestroy()
        stopPlayer()
    }
}
