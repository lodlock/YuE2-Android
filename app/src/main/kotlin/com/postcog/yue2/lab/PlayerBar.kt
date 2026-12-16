package com.postcog.yue2.lab

import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.postcog.yue2.core.diag.Diagnostics
import java.io.File

/**
 * The player at the bottom of the screen: pause, position to the second, and a seek bar. It is
 * hidden until something plays and stays in place while the page scrolls.
 */
class PlayerBar(private val a: MainActivity, private val diag: Diagnostics) {
    private var player: MediaPlayer? = null
    private var file: File? = null
    private var dragging = false
    private val main = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { show(); if (player?.isPlaying == true) main.postDelayed(this, 250) }
    }

    private val time = TextView(a).apply { text = "0:00 / 0:00"; contentDescription = "Playback position" }
    private val pause: Button = a.button("Pause") { pauseOrResume() }
    private val seek = SeekBar(a).apply {
        contentDescription = "Seek"
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, ms: Int, fromUser: Boolean) {
                if (fromUser) time.text = "${clock(ms)} / ${clock(bar.max)}"
            }
            override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                player?.seekTo(bar.progress.toLong(), MediaPlayer.SEEK_CLOSEST)
            }
        })
    }

    val view: View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(a.dp(16), a.dp(4), a.dp(16), a.dp(4))
        setBackgroundColor(0x22888888)
        visibility = View.GONE
        addView(seek, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(36)))
        addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(time, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(pause)
            addView(a.button("Close player") { stop() })
        })
    }

    /** Plays [f] from the start, or stops it when it is the one already loaded. */
    fun toggle(f: File) {
        val same = f == file
        stop()
        if (same) return
        val p = MediaPlayer()
        try {
            p.setDataSource(f.absolutePath)
            p.setOnCompletionListener { show() }
            p.prepare()
            p.start()
        } catch (e: Exception) {
            p.release()
            diag.error("playback", "could not play", mapOf("error" to e.toString()))
            a.toast("Could not play: ${e.message}")
            return
        }
        player = p
        file = f
        seek.max = p.duration
        view.visibility = View.VISIBLE
        diag.info("playback", "playing", mapOf("bytes" to f.length(), "format" to f.extension))
        tick.run()
    }

    private fun pauseOrResume() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else p.start()
        tick.run()
    }

    fun stop() {
        main.removeCallbacks(tick)
        val p = player ?: return
        p.release()
        player = null
        file = null
        view.visibility = View.GONE
        diag.info("playback", "stopped")
    }

    private fun show() {
        val p = player ?: return
        pause.text = if (p.isPlaying) "Pause" else "Resume"
        if (dragging) return
        seek.progress = p.currentPosition
        time.text = "${clock(p.currentPosition)} / ${clock(p.duration)}"
    }

    private fun clock(ms: Int) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)
}
