package com.github.shekohex.whisperpp.wear

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Jediná obrazovka: po otevření rovnou nahrává. Poznámku uloží stisk tlačítka (návrat na
 * ciferník), opakovaný dvojstisk, ťuknutí na displej i přejetí prstem. Zhasnutí displeje
 * nahrávání nepřeruší.
 */
class NoteActivity : Activity(), NoteRecorder.Listener {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var circle: View
    private lateinit var title: TextView
    private lateinit var hint: TextView
    private lateinit var queue: TextView
    private lateinit var discard: TextView
    private var visible = false
    private var beganAt = 0L
    private var askingPermission = false

    /** Displej mohl jen zhasnout - to se pozná až s malým odstupem. */
    private val leaveCheck = Runnable {
        val screenOn = getSystemService(PowerManager::class.java).isInteractive
        if (!visible && !askingPermission && screenOn) leave()
    }
    private val tick = object : Runnable {
        override fun run() {
            val seconds = (SystemClock.elapsedRealtime() - NoteRecorder.startedAt) / 1000
            title.text = getString(R.string.recording, seconds / 60, seconds % 60)
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val launchedAt = launchTime()
        super.onCreate(savedInstanceState)
        // Mikrofon spustit dřív, než se začne kreslit.
        val wasRecording = NoteRecorder.state != NoteRecorder.State.IDLE
        val started = !wasRecording && begin(launchedAt)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildContent())
        NoteRecorder.listener = this
        when {
            // Obrazovka mezitím zanikla a nahrává se dál: spuštění znamená konec.
            wasRecording && savedInstanceState == null -> NoteRecorder.stopAndSave()
            started || wasRecording -> onStateChanged(NoteRecorder.state)
            NoteRecorder.hasPermission(this) -> show(R.string.mic_failed)
            else -> {
                show(R.string.mic_permission)
                askingPermission = true
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
            }
        }
        NoteUploader.prepare(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val now = SystemClock.elapsedRealtime()
        when (NoteRecorder.state) {
            NoteRecorder.State.IDLE -> if (begin(now)) onStateChanged(NoteRecorder.state)
            NoteRecorder.State.SAVING -> Unit
            else -> if (now - beganAt > RESTART_GUARD_MS) NoteRecorder.stopAndSave()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        askingPermission = false
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED &&
            begin(SystemClock.elapsedRealtime())
        ) {
            onStateChanged(NoteRecorder.state)
        }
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
        if (NoteRecorder.listener === this) NoteRecorder.listener = null
        if (isFinishing) NoteRecorder.stopAndSave()
        super.onDestroy()
    }

    override fun onStateChanged(state: NoteRecorder.State) {
        handler.removeCallbacks(tick)
        when (state) {
            NoteRecorder.State.STARTING -> {
                show(R.string.starting)
                showQueue()
            }
            NoteRecorder.State.RECORDING -> {
                circle.visibility = View.VISIBLE
                hint.visibility = View.VISIBLE
                discard.visibility = View.VISIBLE
                tick.run()
            }
            NoteRecorder.State.SAVING, NoteRecorder.State.IDLE -> Unit
        }
    }

    override fun onLevel(level: Float) {
        val scale = 1f + level * LEVEL_SCALE
        circle.scaleX = scale
        circle.scaleY = scale
    }

    override fun onFinished(outcome: NoteRecorder.Outcome) {
        val message = when (outcome) {
            NoteRecorder.Outcome.SAVED -> R.string.saved
            NoteRecorder.Outcome.TOO_SHORT -> R.string.nothing
            NoteRecorder.Outcome.MIC_FAILED -> R.string.mic_failed
            NoteRecorder.Outcome.MIC_SILENT -> R.string.mic_silent
            NoteRecorder.Outcome.DISCARDED -> {
                finishAndRemoveTask()
                return
            }
        }
        show(message)
        handler.postDelayed({ finishAndRemoveTask() }, if (visible) RESULT_MS else 0L)
    }

    /** Když kvůli stisku vznikl i proces appky, počítá se čas od jeho zrodu. */
    private fun launchTime(): Long {
        val now = SystemClock.elapsedRealtime()
        val process = Process.getStartElapsedRealtime()
        return if (now - process < COLD_START_MS) process else now
    }

    private fun begin(launchedAt: Long): Boolean {
        handler.removeCallbacksAndMessages(null)
        beganAt = SystemClock.elapsedRealtime()
        return NoteRecorder.start(this, launchedAt)
    }

    /** Uživatel odešel z appky se svítícím displejem. */
    private fun leave() {
        if (NoteRecorder.state == NoteRecorder.State.IDLE) finishAndRemoveTask() else NoteRecorder.stopAndSave()
    }

    private fun show(message: Int) {
        title.setText(message)
        circle.visibility = View.INVISIBLE
        hint.visibility = View.INVISIBLE
        discard.visibility = View.INVISIBLE
        queue.visibility = View.GONE
    }

    /** Kolik poznámek zůstalo v hodinkách z dřívějška a proč. */
    private fun showQueue() {
        val count = NoteFiles.of(this).pending().size
        if (count == 0) return
        val reason = NoteUploader.lastError(this)
        queue.text = if (reason == null) getString(R.string.waiting, count)
        else getString(R.string.waiting_reason, count, reason)
        queue.visibility = View.VISIBLE
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildContent(): View {
        circle = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(RED)
            }
        }
        title = label(TITLE_SP, Color.WHITE)
        hint = label(SMALL_SP, GREY).apply { setText(R.string.hint) }
        queue = label(SMALL_SP, AMBER).apply { visibility = View.GONE }
        discard = label(DISCARD_SP, Color.WHITE).apply {
            setText(R.string.discard)
            setPadding(dp(20), dp(8), dp(20), dp(14))
            setOnClickListener { NoteRecorder.discard() }
        }
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            clipChildren = false
            addView(circle, LinearLayout.LayoutParams(dp(CIRCLE_DP), dp(CIRCLE_DP)))
            addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
            addView(hint, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(queue, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(2) })
        }
        return FrameLayout(this).apply {
            clipChildren = false
            addView(center, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
                setMargins(dp(18), dp(12), dp(18), dp(36))
            })
            addView(discard, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            setOnClickListener { leave() }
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
        const val COLD_START_MS = 5_000L
        const val REQUEST_MIC = 1
        const val CIRCLE_DP = 44
        const val TITLE_SP = 26f
        const val SMALL_SP = 12f
        const val DISCARD_SP = 14f
        const val RED = 0xFFD93025.toInt()
        const val GREY = 0xFFBDC1C6.toInt()
        const val AMBER = 0xFFFDD663.toInt()
        const val LEVEL_SCALE = 0.5f
        const val TICK_MS = 250L
        const val RESULT_MS = 900L
        const val LEAVE_CHECK_MS = 400L
        const val RESTART_GUARD_MS = 1_200L
    }
}
