package com.example.partymusic

import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    class Song(val uri: Uri, val name: String, val drops: List<Double>, val duration: Double)

    private val fallbackSeconds = 60.0
    private val songs = ArrayList<Song>()
    private var player: MediaPlayer? = null
    private var current: Song? = null
    private var stopAt = 0.0
    private var running = false
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var status: TextView
    private lateinit var listView: TextView
    private lateinit var startBtn: Button

    private val picker = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) analyse(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val addBtn = Button(this).apply { text = "Add songs" }
        startBtn = Button(this).apply { text = "Start" }
        val skipBtn = Button(this).apply { text = "Skip" }
        row.addView(addBtn)
        row.addView(startBtn)
        row.addView(skipBtn)

        listView = TextView(this).apply { textSize = 16f }
        val scroll = ScrollView(this).apply { addView(listView) }
        status = TextView(this).apply {
            text = "Add some songs to begin."
            setPadding(0, 24, 0, 0)
        }

        root.addView(row)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(status)
        setContentView(root)

        addBtn.setOnClickListener { picker.launch(arrayOf("audio/*")) }
        startBtn.setOnClickListener { toggle() }
        skipBtn.setOnClickListener { if (running) nextSong() }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) return c.getString(i)
        }
        return uri.lastPathSegment ?: "song"
    }

    private fun analyse(uris: List<Uri>) {
        Thread {
            for ((n, uri) in uris.withIndex()) {
                val name = displayName(uri)
                runOnUiThread { status.text = "Analysing ${n + 1} of ${uris.size}: $name" }
                try {
                    val r = DropDetector.analyse(this, uri)
                    songs.add(Song(uri, name, r.drops, r.durationSec))
                    runOnUiThread { refreshList() }
                } catch (e: Exception) {
                    runOnUiThread { status.text = "Could not read $name" }
                }
            }
            runOnUiThread { status.text = "Ready. ${songs.size} songs loaded." }
        }.start()
    }

    private fun refreshList() {
        listView.text = songs.joinToString("\n\n") { "${it.name}\n${it.drops.size} drops found" }
    }

    private fun toggle() {
        if (running) {
            running = false
            handler.removeCallbacksAndMessages(null)
            player?.release()
            player = null
            startBtn.text = "Start"
            status.text = "Stopped."
        } else if (songs.isNotEmpty()) {
            running = true
            startBtn.text = "Stop"
            nextSong()
            handler.post(tick)
        }
    }

    private fun nextSong() {
        if (songs.isEmpty()) return
        val choices = songs.filter { it !== current }.ifEmpty { songs }
        val song = choices.random()

        val start: Double
        val stop: Double
        when {
            song.drops.size >= 2 -> {
                val i = (0 until song.drops.size - 1).random()
                start = song.drops[i]
                stop = song.drops[i + 1]
            }
            song.drops.size == 1 -> {
                start = song.drops[0]
                stop = minOf(start + fallbackSeconds, song.duration)
            }
            else -> {
                start = minOf(30.0, maxOf(0.0, song.duration - fallbackSeconds))
                stop = minOf(start + fallbackSeconds, song.duration)
            }
        }

        player?.release()
        try {
            val p = MediaPlayer()
            p.setDataSource(this, song.uri)
            p.prepare()
            p.seekTo((start * 1000).toInt())
            p.setVolume(0f, 0f)
            p.start()
            player = p
            fadeIn(p)
        } catch (e: Exception) {
            songs.remove(song)
            refreshList()
            status.text = "Problem playing ${song.name}, removed it."
            if (songs.isEmpty()) toggle()
            return
        }
        current = song
        stopAt = stop
        status.text = "Playing ${song.name} from ${start.toInt()} s"
    }

    private fun fadeIn(p: MediaPlayer) {
        var step = 0
        val r = object : Runnable {
            override fun run() {
                step++
                val v = step / 8f
                try { p.setVolume(v, v) } catch (e: Exception) { return }
                if (step < 8) handler.postDelayed(this, 100)
            }
        }
        handler.post(r)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val p = player
            if (p == null) {
                nextSong()
            } else {
                try {
                    val now = p.currentPosition / 1000.0
                    if (!p.isPlaying || now >= stopAt) nextSong()
                } catch (e: Exception) {
                    nextSong()
                }
            }
            handler.postDelayed(this, 100)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        player?.release()
    }
}
