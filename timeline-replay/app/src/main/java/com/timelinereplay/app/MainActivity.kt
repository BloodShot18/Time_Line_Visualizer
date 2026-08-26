package com.timelinereplay.app

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import com.timelinereplay.app.demo.DemoData
import com.timelinereplay.app.render.FilmRenderer
import com.timelinereplay.app.timeline.TimelineParser
import com.timelinereplay.app.timeline.Trip
import com.timelinereplay.app.video.VideoExporter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private sealed interface Source
    private data class FileSource(val uri: Uri) : Source
    private object DemoSource : Source

    private lateinit var scrollWelcome: View
    private lateinit var cardWorking: View
    private lateinit var cardPreview: View
    private lateinit var tvStage: TextView
    private lateinit var tvDetail: TextView
    private lateinit var progress: ProgressBar
    private lateinit var tvCancel: TextView
    private lateinit var videoView: VideoView
    private lateinit var btnSave: Button

    private var currentVideo: File? = null
    private var savedAlready = false

    private val io = Executors.newSingleThreadExecutor()

    @Volatile
    private var cancelled = false

    private val pickJson =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) runPipeline(FileSource(uri))
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()

        findViewById<Button>(R.id.btn_pick).setOnClickListener {
            pickJson.launch(arrayOf("*/*"))
        }
        findViewById<Button>(R.id.btn_demo).setOnClickListener { runPipeline(DemoSource) }
        tvCancel.setOnClickListener {
            cancelled = true
            showWelcome()
            toast(getString(R.string.cancelled_toast))
        }
        btnSave.setOnClickListener { onSaveClicked() }
        findViewById<Button>(R.id.btn_restart).setOnClickListener { resetToWelcome() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    cardWorking.visibility == View.VISIBLE -> {
                        cancelled = true
                        showWelcome()
                    }
                    cardPreview.visibility == View.VISIBLE -> resetToWelcome()
                    else -> finish()
                }
            }
        })

        showWelcome()
    }

    override fun onDestroy() {
        cancelled = true
        io.shutdownNow()
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Pipeline
    // ------------------------------------------------------------------

    private fun runPipeline(source: Source) {
        cancelled = false
        savedAlready = false
        showWorking(getString(R.string.stage_reading), -1)

        io.execute {
            try {
                // 1 · Parse --------------------------------------------------
                val trip: Trip = when (source) {
                    is FileSource -> {
                        val stream = contentResolver.openInputStream(source.uri)
                            ?: throw IllegalStateException(getString(R.string.err_cant_open))
                        TimelineParser.parse(stream, displayName(source.uri))
                    }
                    DemoSource -> DemoData.buildTrip()
                }
                if (trip.wasTruncated) {
                    ui { toast(getString(R.string.truncated_toast)) }
                }
                ui { showWorking(getString(R.string.stage_designing), -1) }

                // 2 · Render & encode ----------------------------------------
                val renderer = FilmRenderer(VIDEO_FPS, VIDEO_W, VIDEO_H, trip)
                val outFile = File(cacheDir, "timeline_replay_${System.currentTimeMillis()}.mp4")
                VideoExporter().export(
                    renderer,
                    outFile,
                    onProgress = { done, total ->
                        if (done % 10 == 0 || done == total) {
                            val pct = done * 100 / total
                            ui { showWorking(getString(R.string.stage_encoding_fmt, pct), pct) }
                        }
                    },
                    isCancelled = { cancelled }
                )

                // 3 · Preview -------------------------------------------------
                currentVideo = outFile
                val seconds = renderer.totalFrames / renderer.fps
                ui { showPreview(trip.stats.pointCount, seconds) }
            } catch (e: Exception) {
                handleFailure(e)
            }
        }
    }

    private fun handleFailure(e: Exception) {
        if (cancelled || e is InterruptedException) {
            ui { showWelcome() }
            return
        }
        ui {
            showWelcome()
            AlertDialog.Builder(this)
                .setTitle(R.string.err_title)
                .setMessage(getString(R.string.err_generic, e.message ?: e.javaClass.simpleName))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    // ------------------------------------------------------------------
    // Saving
    // ------------------------------------------------------------------

    private fun onSaveClicked() {
        val file = currentVideo ?: return
        if (savedAlready) {
            toast(getString(R.string.already_saved))
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ActivityCompat.checkSelfPermission(
                this, Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQ_SAVE
            )
            return
        }
        saveVideo(file)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_SAVE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                currentVideo?.let { saveVideo(it) }
            } else {
                toast(getString(R.string.storage_denied))
            }
        }
    }

    private fun saveVideo(file: File) {
        btnSave.isEnabled = false
        btnSave.text = getString(R.string.saving)
        io.execute {
            try {
                val where = saveToGallery(file)
                ui {
                    savedAlready = true
                    btnSave.isEnabled = false
                    btnSave.text = "✓ Saved"
                    toast(getString(R.string.saved_toast_fmt, where))
                }
            } catch (e: Exception) {
                ui {
                    btnSave.isEnabled = true
                    btnSave.text = getString(R.string.save_btn)
                    toast(getString(R.string.save_failed_fmt, e.message ?: "?"))
                }
            }
        }
    }

    /** Copies the rendered clip into the public Movies folder; returns its display path. */
    private fun saveToGallery(file: File): String {
        val name = newFileName()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Timeline Replay")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val item = resolver.insert(collection, values)
                ?: throw IllegalStateException("Could not create media entry")
            resolver.openOutputStream(item)?.use { out ->
                FileInputStream(file).use { it.copyTo(out, 1 shl 16) }
            } ?: throw IllegalStateException("Could not open output stream")
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(item, values, null, null)
            "Movies/Timeline Replay/$name"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "Timeline Replay"
            )
            if (!dir.exists()) dir.mkdirs()
            val dest = File(dir, name)
            FileInputStream(file).use { input ->
                FileOutputStream(dest).use { input.copyTo(it, 1 shl 16) }
            }
            android.media.MediaScannerConnection.scanFile(
                this, arrayOf(dest.absolutePath), arrayOf("video/mp4"), null
            )
            dest.absolutePath
        }
    }

    private fun newFileName(): String =
        "Timeline-Replay-" +
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".mp4"

    // ------------------------------------------------------------------
    // Screen states
    // ------------------------------------------------------------------

    private fun showWelcome() {
        scrollWelcome.visibility = View.VISIBLE
        cardWorking.visibility = View.GONE
        cardPreview.visibility = View.GONE
        videoView.stopPlayback()
    }

    private fun resetToWelcome() {
        cancelled = true
        currentVideo = null
        showWelcome()
    }

    private fun showWorking(stageText: String, pct: Int) {
        scrollWelcome.visibility = View.GONE
        cardPreview.visibility = View.GONE
        cardWorking.visibility = View.VISIBLE
        tvStage.text = stageText
        if (pct < 0) {
            progress.isIndeterminate = true
            tvDetail.text = ""
        } else {
            progress.isIndeterminate = false
            progress.progress = pct.coerceIn(0, 100)
            tvDetail.text = "$pct%"
        }
    }

    private fun showPreview(locationCount: Int, seconds: Int) {
        scrollWelcome.visibility = View.GONE
        cardWorking.visibility = View.GONE
        cardPreview.visibility = View.VISIBLE

        findViewById<TextView>(R.id.tv_meta).text =
            getString(R.string.ready_meta_fmt, locationCount, seconds)
        btnSave.isEnabled = true
        btnSave.text = getString(R.string.save_btn)
        savedAlready = false

        val file = currentVideo ?: return
        videoView.setVideoPath(file.absolutePath)
        val controller = MediaController(this)
        controller.setAnchorView(videoView)
        videoView.setMediaController(controller)
        videoView.setOnPreparedListener { mp -> mp.isLooping = true }
        videoView.start()
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    private fun bindViews() {
        scrollWelcome = findViewById(R.id.scroll_welcome)
        cardWorking = findViewById(R.id.card_working)
        cardPreview = findViewById(R.id.card_preview)
        tvStage = findViewById(R.id.tv_stage)
        tvDetail = findViewById(R.id.tv_detail)
        progress = findViewById(R.id.progress)
        tvCancel = findViewById(R.id.tv_cancel)
        videoView = findViewById(R.id.video_view)
        btnSave = findViewById(R.id.btn_save)
    }

    private fun displayName(uri: Uri): String {
        var name = "timeline.json"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)?.let { name = it }
                }
            }
        return name
    }

    private fun ui(block: () -> Unit) = runOnUiThread(block)

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private companion object {
        const val VIDEO_W = 720
        const val VIDEO_H = 1280
        const val VIDEO_FPS = 24
        const val REQ_SAVE = 41
    }
}
