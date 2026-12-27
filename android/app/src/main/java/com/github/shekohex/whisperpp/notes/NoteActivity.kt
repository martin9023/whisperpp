package com.github.shekohex.whisperpp.notes

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.github.shekohex.whisperpp.R
import com.github.shekohex.whisperpp.bubble.BubbleService
import com.github.shekohex.whisperpp.core.audio.AudioRecorder
import kotlinx.coroutines.launch

/**
 * Obrazovka hlasové poznámky: po otevření rovnou nahrává, i nad zámkem. Ťuknutí, zhasnutí
 * displeje, odchod nebo opakované spuštění tlačítkem poznámku uloží a odešle.
 */
class NoteActivity : ComponentActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var title: TextView
    private lateinit var hint: TextView
    private lateinit var circle: ImageView
    private lateinit var discard: TextView
    private var startedAt = 0L
    private var owns = false
    private var visible = false

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = save()
    }
    /** Nad zámkem Android obrazovku při otevření krátce zastaví a zase pustí - proto s odstupem. */
    private val leaveCheck = Runnable { if (!visible) save() }
    private val tick = object : Runnable {
        override fun run() {
            val seconds = (SystemClock.elapsedRealtime() - startedAt) / 1000
            title.text = getString(R.string.note_recording, seconds / 60, seconds % 60)
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildContent())
        ContextCompat.registerReceiver(
            this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        if (AudioRecorder.hasPermission(this)) {
            begin()
        } else {
            show(R.string.note_no_microphone)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
        }
        lifecycleScope.launch {
            NoteRecorder.level.collect { level ->
                val scale = 1f + level * LEVEL_SCALE
                circle.scaleX = scale
                circle.scaleY = scale
            }
        }
        lifecycleScope.launch {
            // Nahrávání skončilo samo (chyba nebo časový limit).
            NoteRecorder.state.collect { state ->
                if (owns && state == NoteRecorder.State.IDLE) {
                    owns = false
                    close()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!owns) begin() else if (SystemClock.elapsedRealtime() - startedAt > RESTART_GUARD_MS) save()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MIC && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) begin()
    }

    override fun onStart() {
        super.onStart()
        visible = true
        handler.removeCallbacks(leaveCheck)
    }

    override fun onStop() {
        visible = false
        handler.postDelayed(leaveCheck, LEAVE_CHECK_MS)
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        unregisterReceiver(screenOff)
        if (owns) NoteRecorder.stopAndSave(this)
        super.onDestroy()
    }

    private fun begin() {
        handler.removeCallbacksAndMessages(null)
        if (!NoteRecorder.start(this)) {
            show(if (NoteRecorder.isActive || BubbleService.isRecording) R.string.note_busy else R.string.note_no_microphone)
            return
        }
        owns = true
        startedAt = SystemClock.elapsedRealtime()
        hint.visibility = View.VISIBLE
        discard.visibility = View.VISIBLE
        tick.run()
    }

    private fun save() {
        if (!owns) {
            if (!visible) finishAndRemoveTask()
            return
        }
        owns = false
        NoteRecorder.stopAndSave(this)
        show(R.string.note_done)
        close()
    }

    private fun discardNote() {
        if (!owns) return
        owns = false
        NoteRecorder.cancel(this)
        finishAndRemoveTask()
    }

    private fun close() {
        handler.postDelayed({ finishAndRemoveTask() }, if (visible) DONE_MS else 0L)
    }

    private fun show(@StringRes message: Int) {
        handler.removeCallbacks(tick)
        title.setText(message)
        hint.visibility = View.INVISIBLE
        discard.visibility = View.INVISIBLE
    }

    private fun buildContent(): View {
        circle = ImageView(this).apply {
            setImageResource(R.drawable.ic_note_launcher)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        title = label(TITLE_SP, Color.WHITE).apply { setText(R.string.note_starting) }
        hint = label(HINT_SP, HINT_COLOR).apply { setText(R.string.note_hint) }
        discard = label(HINT_SP, Color.WHITE).apply {
            setText(R.string.note_cancel)
            setPadding(dp(32), dp(20), dp(32), dp(20))
            setOnClickListener { discardNote() }
        }
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(circle, LinearLayout.LayoutParams(dp(CIRCLE_DP), dp(CIRCLE_DP)))
            addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(56) })
            addView(hint, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        }
        return FrameLayout(this).apply {
            setPadding(dp(24), dp(24), dp(24), dp(48))
            clipToPadding = false
            addView(center, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(discard, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            setOnClickListener { if (owns) save() else finishAndRemoveTask() }
        }
    }

    private fun label(sizeSp: Float, color: Int) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        gravity = Gravity.CENTER
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private companion object {
        const val REQUEST_MIC = 1
        const val CIRCLE_DP = 132
        const val TITLE_SP = 28f
        const val HINT_SP = 16f
        const val HINT_COLOR = 0xFFCAC4D0.toInt()
        const val LEVEL_SCALE = 0.35f
        const val TICK_MS = 250L
        const val DONE_MS = 600L
        const val LEAVE_CHECK_MS = 700L
        const val RESTART_GUARD_MS = 1_200L
    }
}
