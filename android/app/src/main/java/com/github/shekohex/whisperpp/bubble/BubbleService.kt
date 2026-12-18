package com.github.shekohex.whisperpp.bubble

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.animation.ValueAnimator
import android.content.res.Configuration
import android.graphics.Rect
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.github.shekohex.whisperpp.R
import com.github.shekohex.whisperpp.app.appContainer
import com.github.shekohex.whisperpp.core.audio.AmplitudeMeter
import com.github.shekohex.whisperpp.core.audio.AudioRecorder
import com.github.shekohex.whisperpp.data.RuntimeConfigLoader
import com.github.shekohex.whisperpp.ime.SttRequestFactory
import com.github.shekohex.whisperpp.ime.SttTranscriber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Plovoucí bublina na diktování (jako Wispr Flow), mimo klávesnici.
 *
 * Ťuk = začni nahrávat, další ťuk = pošli na nastavený STT provider a vlož text do pole,
 * které má zrovna fokus. Podržení během nahrávání = zrušit. Bublinu jde přetáhnout
 * nebo švihnutím hodit k okraji.
 * Bublina je vidět jen když je otevřená klávesnice (a vždy během nahrávání / zpracování).
 *
 * Běží jako služba Přístupnosti: jen ta smí kreslit nad ostatními appkami bez dalšího
 * oprávnění a vložit text do cizího pole. Okno bubliny je NOT_FOCUSABLE, takže pole fokus neztratí.
 */
class BubbleService : AccessibilityService() {

    private enum class State { IDLE, RECORDING, PROCESSING }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private var bubble: BubbleView? = null
    private var flashJob: Job? = null
    private var levelJob: Job? = null
    private var flashing = false
    private lateinit var params: WindowManager.LayoutParams
    private var recorder: AudioRecorder? = null
    private var state = State.IDLE
    private var lastPackage: String? = null
    private var keyboardVisible = false
    private var workJob: Job? = null
    /** Poslední pole, do kterého šlo psát (záloha, když findFocus po přepisu nic nenajde). */
    private var lastEditable: AccessibilityNodeInfo? = null
    private var snapAnimator: ValueAnimator? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WindowManager::class.java)
        showBubble()
        refreshKeyboardVisibility()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()
        if (pkg != null && pkg != packageName && pkg != SYSTEM_UI) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED
            ) {
                lastPackage = pkg
            }
        }
        rememberEditable(event)
        refreshKeyboardVisibility()
    }

    private fun rememberEditable(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        if (type != AccessibilityEvent.TYPE_VIEW_FOCUSED &&
            type != AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED &&
            type != AccessibilityEvent.TYPE_VIEW_CLICKED &&
            type != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        ) return
        if (event.packageName?.toString() == packageName) return
        val source = runCatching { event.source }.getOrNull() ?: return
        if (source.isEditable) lastEditable = source
    }

    /** Postranní tlačítko myši (vpřed) = stejné jako ťuk na bublinu. */
    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null || event.keyCode != KeyEvent.KEYCODE_FORWARD) return false
        if (event.action == KeyEvent.ACTION_UP && event.repeatCount == 0) onTap()
        return true
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Po otočení displeje vrátit bublinu do viditelné plochy.
        val view = bubble ?: return
        view.post { restorePosition() }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        recorder?.cancel()
        recorder?.release()
        stopRecordingForeground()
        snapAnimator?.cancel()
        bubble?.let { runCatching { windowManager.removeView(it) } }
        bubble = null
        scope.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- bublina

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        val margin = dp(PULSE_DP)
        val size = dp(BUBBLE_DP) + 2 * margin
        val metrics = resources.displayMetrics

        val frame = BubbleView(this, dp(BUBBLE_DP), margin).apply {
            contentDescription = "Whisper++ diktování"
        }
        bubble = frame
        applyLook()

        params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = metrics.widthPixels - size - dp(8)
            y = (metrics.heightPixels * DEFAULT_Y_FRACTION).toInt()
        }

        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false
        var velocity: VelocityTracker? = null
        // Rychlost se měří v souřadnicích displeje - okno bubliny se hýbe s prstem.
        fun track(event: MotionEvent) {
            val copy = MotionEvent.obtain(event)
            copy.setLocation(event.rawX, event.rawY)
            velocity?.addMovement(copy)
            copy.recycle()
        }
        val longPress = Runnable {
            if (!dragging) {
                longPressed = true
                frame.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLongPress()
            }
        }

        frame.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    longPressed = false
                    velocity?.recycle()
                    velocity = VelocityTracker.obtain()
                    track(event)
                    view.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    track(event)
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        view.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        val b = allowedArea()
                        params.x = (startX + dx.toInt()).coerceIn(b.left, b.right)
                        params.y = (startY + dy.toInt()).coerceIn(b.top, b.bottom)
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    view.removeCallbacks(longPress)
                    track(event)
                    val tracker = velocity
                    tracker?.computeCurrentVelocity(1000)
                    val vx = tracker?.xVelocity ?: 0f
                    val vy = tracker?.yVelocity ?: 0f
                    tracker?.recycle()
                    velocity = null
                    if (dragging) {
                        val minFling = dp(FLING_MIN_DP_S).toFloat()
                        if (hypot(vx, vy) > minFling) fling(vx, vy) else snapToEdge(animate = true, persist = true)
                    } else if (!longPressed) {
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onTap()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    view.removeCallbacks(longPress)
                    velocity?.recycle()
                    velocity = null
                    if (dragging) snapToEdge(animate = true, persist = true)
                    true
                }
                else -> false
            }
        }

        frame.visibility = View.GONE
        runCatching { windowManager.addView(frame, params) }
            .onFailure { Log.e(TAG, "Bublinu se nepodařilo zobrazit", it) }
        // Pozice se načte z uložené (strana + výška) - až když je známá velikost displeje.
        frame.post { restorePosition() }
    }

    /**
     * Kam smí levý horní roh okna bubliny. Kruh musí být celý vidět (mimo výřez
     * a systémové lišty); průhledný okraj pro pulzování smí přesahovat.
     */
    private fun allowedArea(): Rect {
        val margin = dp(PULSE_DP)
        val size = params.width
        val width: Int
        val height: Int
        val insets = Rect()
        var w = 0
        var h = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Služba nemá vlastní okno - currentWindowMetrics občas vrátí prázdné
            // rozměry (pak bublina skončila vlevo nahoře). Záloha: celý displej.
            val candidates = listOf(
                { windowManager.currentWindowMetrics },
                { windowManager.maximumWindowMetrics },
            )
            for (get in candidates) {
                val m = runCatching { get() }.getOrNull() ?: continue
                if (m.bounds.width() < 2 * size || m.bounds.height() < 2 * size) continue
                w = m.bounds.width()
                h = m.bounds.height()
                runCatching {
                    val i = m.windowInsets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                    )
                    insets.set(i.left, i.top, i.right, i.bottom)
                }
                break
            }
        }
        if (w < 2 * size || h < 2 * size) {
            val dm = resources.displayMetrics
            w = dm.widthPixels
            h = dm.heightPixels
            insets.setEmpty()
        }
        if (insets.left + insets.right >= w - size || insets.top + insets.bottom >= h - size) insets.setEmpty()
        width = w
        height = h
        val left = insets.left - margin
        val top = insets.top - margin
        val right = (width - insets.right - size + margin).coerceAtLeast(left)
        val bottom = (height - insets.bottom - size + margin).coerceAtLeast(top)
        return Rect(left, top, right, bottom)
    }

    /**
     * Hod švihnutím: bublina doletí k boční hraně ve směru švihu (u svislého švihu
     * k bližší) a ve výšce, kam by setrvačností dojela - vždy celá na displeji.
     */
    private fun fling(vx: Float, vy: Float) {
        val b = allowedArea()
        val gap = dp(EDGE_GAP_DP)
        val leftX = b.left + gap
        val rightX = (b.right - gap).coerceAtLeast(leftX)
        val toLeft = if (abs(vx) >= dp(FLING_MIN_DP_S) / 2) {
            vx < 0
        } else {
            params.x + params.width / 2 < (b.left + b.right + params.width) / 2
        }
        val targetY = (params.y + vy * FLING_PROJECT_S).toInt().coerceIn(b.top, b.bottom)
        moveTo(if (toLeft) leftX else rightX, targetY, animate = true, durationMs = FLING_MS, persist = true)
    }

    /** Přichytí bublinu k bližší boční hraně - nikdy ne za ni. */
    private fun snapToEdge(animate: Boolean, persist: Boolean = false) {
        val b = allowedArea()
        val gap = dp(EDGE_GAP_DP)
        val leftX = b.left + gap
        val rightX = (b.right - gap).coerceAtLeast(leftX)
        val targetX = if (params.x + params.width / 2 < (b.left + b.right + params.width) / 2) leftX else rightX
        val targetY = params.y.coerceIn(b.top, b.bottom)
        moveTo(targetX, targetY, animate, SNAP_MS, persist)
    }

    /**
     * Vrátí bublinu tam, kde ji uživatel naposled nechal: uložená je strana
     * (vlevo/vpravo) a výška jako podíl volné plochy, takže sedí i po otočení,
     * restartu služby nebo aktualizaci. Nic neukládá.
     */
    private fun restorePosition() {
        if (bubble == null || snapAnimator?.isRunning == true) return
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val b = allowedArea()
        val gap = dp(EDGE_GAP_DP)
        val leftX = b.left + gap
        val rightX = (b.right - gap).coerceAtLeast(leftX)
        val right = prefs.getBoolean(KEY_RIGHT, true)
        val fraction = prefs.getFloat(KEY_Y_FRACTION, DEFAULT_Y_FRACTION).coerceIn(0f, 1f)
        val y = b.top + ((b.bottom - b.top) * fraction).toInt()
        moveTo(if (right) rightX else leftX, y, animate = false, durationMs = 0L, persist = false)
    }

    /** Uloží, kde bublina je (strana + výška) - jen po tažení / hodu uživatelem. */
    private fun savePosition() {
        val b = allowedArea()
        val right = params.x + params.width / 2 >= (b.left + b.right + params.width) / 2
        val range = b.bottom - b.top
        val fraction = if (range > 0) ((params.y - b.top).toFloat() / range).coerceIn(0f, 1f) else DEFAULT_Y_FRACTION
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_RIGHT, right).putFloat(KEY_Y_FRACTION, fraction).apply()
    }

    private fun moveTo(targetX: Int, targetY: Int, animate: Boolean, durationMs: Long, persist: Boolean) {
        val view = bubble ?: return
        val save = { if (persist) savePosition() }
        snapAnimator?.cancel()
        if (!animate || view.windowToken == null) {
            params.x = targetX
            params.y = targetY
            runCatching { windowManager.updateViewLayout(view, params) }
            save()
            return
        }
        val fromX = params.x
        val fromY = params.y
        snapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                val f = it.animatedValue as Float
                params.x = (fromX + (targetX - fromX) * f).toInt()
                params.y = (fromY + (targetY - fromY) * f).toInt()
                runCatching { windowManager.updateViewLayout(view, params) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) = save()
            })
            start()
        }
    }

    private fun applyLook() {
        val view = bubble ?: return
        if (flashing && state == State.IDLE) return
        view.look = when (state) {
            State.IDLE -> BubbleView.Look.IDLE
            State.RECORDING -> BubbleView.Look.RECORDING
            State.PROCESSING -> BubbleView.Look.PROCESSING
        }
    }

    /** Krátce ukáže výsledek (fajfka / vykřičník) a vrátí bublinu do klidu. */
    private fun flash(look: BubbleView.Look, durationMs: Long) {
        flashJob?.cancel()
        flashing = true
        bubble?.look = look
        updateVisibility()
        flashJob = scope.launch {
            delay(durationMs)
            flashing = false
            applyLook()
            updateVisibility()
        }
    }

    private fun stopFlash() {
        flashJob?.cancel()
        flashing = false
    }

    private fun refreshKeyboardVisibility() {
        keyboardVisible = runCatching {
            windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }.getOrDefault(keyboardVisible)
        updateVisibility()
    }

    private fun updateVisibility() {
        val view = bubble ?: return
        val visible = keyboardVisible || state != State.IDLE || flashing
        val target = if (visible) View.VISIBLE else View.GONE
        if (view.visibility != target) {
            if (target == View.VISIBLE) restorePosition()
            view.visibility = target
        }
    }

    private fun setState(newState: State) {
        state = newState
        if (newState != State.IDLE) stopFlash()
        if (newState == State.RECORDING) watchLevel() else stopLevel()
        applyLook()
        updateVisibility()
    }

    private fun watchLevel() {
        levelJob?.cancel()
        val rec = recorder ?: return
        levelJob = scope.launch { rec.level.collect { bubble?.level = it } }
    }

    private fun stopLevel() {
        levelJob?.cancel()
        levelJob = null
        bubble?.level = 0f
    }

    // ---------------------------------------------------------------- ovládání

    private fun onTap() {
        when (state) {
            State.IDLE -> startRecording()
            State.RECORDING -> stopAndTranscribe()
            State.PROCESSING -> toast("Ještě zpracovávám předchozí diktát…")
        }
    }

    private fun onLongPress() {
        if (state == State.RECORDING) {
            recorder?.cancel()
            stopRecordingForeground()
            setState(State.IDLE)
            toast("Nahrávání zrušeno")
        }
    }

    private fun startRecording() {
        if (!AudioRecorder.hasPermission(this)) {
            toast("Whisper++ nemá povolený mikrofon - otevři appku a povol ho.")
            return
        }
        startRecordingForeground()
        val rec = recorder ?: AudioRecorder(this, scope, AmplitudeMeter()).also { recorder = it }
        val file = File(cacheDir, "bubble-${System.currentTimeMillis()}.wav")
        setState(State.RECORDING)
        scope.launch {
            rec.start(file).onFailure {
                Log.e(TAG, "Nahrávání nešlo spustit", it)
                stopRecordingForeground()
                setState(State.IDLE)
                flash(BubbleView.Look.ERROR, ERROR_MS)
                report("Nahrávání nešlo spustit: ${it.message}")
            }
        }
    }

    private fun stopAndTranscribe() {
        val rec = recorder ?: return
        val targetPackage = lastPackage
        setState(State.PROCESSING)
        workJob = scope.launch {
            val stopped = rec.stopDetailed()
            stopRecordingForeground()
            val file = stopped.getOrElse {
                setState(State.IDLE)
                flash(BubbleView.Look.ERROR, ERROR_MS)
                report("Nahrávání selhalo: ${it.message}")
                return@launch
            }.file
            var result = BubbleView.Look.ERROR
            try {
                val text = transcribe(file, targetPackage)
                if (text.isBlank()) {
                    report("Nic jsem neslyšel")
                } else if (insert(text)) {
                    result = BubbleView.Look.DONE
                }
            } catch (e: Exception) {
                Log.e(TAG, "Přepis selhal", e)
                report("Přepis selhal: ${e.message}")
            } finally {
                file.delete()
                setState(State.IDLE)
                flash(result, if (result == BubbleView.Look.DONE) DONE_MS else ERROR_MS)
            }
        }
    }

    // ---------------------------------------------------------------- přepis

    private suspend fun transcribe(file: File, targetPackage: String?): String {
        val c = appContainer
        c.awaitMigrations(MIGRATIONS_WAIT_MS)
        val config = RuntimeConfigLoader(
            dataStore = c.settingsDataStore,
            repository = c.settingsRepository,
            hasCredential = { !c.secretsStore.getProviderApiKey(it).isNullOrBlank() },
        )
        val snapshot = config.load(targetPackage)
        val providerId = snapshot.effective.sttProviderId
        val modelId = snapshot.effective.sttModelId
        val provider = snapshot.provider(providerId)
            ?: error("není vybraný poskytovatel přepisu (nastav ho v appce)")
        val stt = SttTranscriber(this, c.providerFactory)
        val requests = SttRequestFactory(
            scriptConversion = stt::scriptConversion,
            audioMediaType = SttTranscriber.MEDIA_TYPE_WAV,
            vocabulary = { c.dictionaryRepository.vocabulary.first() },
        )
        val request = requests.create(snapshot.prefs, provider, modelId, snapshot.mode.languageCode)
        return stt.transcribe(file, request).getOrThrow().trim()
    }

    // ---------------------------------------------------------------- vložení textu

    /**
     * Vrací true, když text skončil v poli (ne jen ve schránce).
     *
     * Pole hledáme několika cestami (fokus v aktivním okně, fokus ve všech oknech,
     * naposledy použité pole z událostí) a pár pokusů opakujeme s krátkou pauzou -
     * po ťuknutí na bublinu nebo když mezitím zmizí klávesnice se fokus chvíli hledá.
     */
    private suspend fun insert(text: String): Boolean {
        val clipboard = getSystemService(ClipboardManager::class.java)
        repeat(INSERT_ATTEMPTS) { attempt ->
            for (node in candidateFields()) {
                if (insertInto(node, text, clipboard)) {
                    Log.i(TAG, "Vloženo do pole (pokus ${attempt + 1})")
                    return true
                }
            }
            delay(INSERT_RETRY_MS)
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("Whisper++", text))
        report("Pole jsem nenašel - text je ve schránce")
        return false
    }

    private fun candidateFields(): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        fun add(node: AccessibilityNodeInfo?) {
            if (node != null && node.isEditable && node.packageName?.toString() != packageName) {
                result += node
            }
        }
        add(runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull())
        runCatching {
            windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .sortedByDescending { it.isFocused || it.isActive }
                .forEach { w -> add(w.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)) }
        }
        lastEditable?.let { node -> if (runCatching { node.refresh() }.getOrDefault(false)) add(node) }
        return result
    }

    private fun insertInto(node: AccessibilityNodeInfo, text: String, clipboard: ClipboardManager): Boolean {
        val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val cursor = node.textSelectionStart.takeIf { it in 0..existing.length } ?: existing.length
        val needsSpace = cursor > 0 && !existing[cursor - 1].isWhitespace()
        val piece = if (needsSpace) " $text" else text

        if (!node.isFocused) runCatching { node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        clipboard.setPrimaryClip(ClipData.newPlainText("Whisper++", piece))
        if (runCatching { node.performAction(AccessibilityNodeInfo.ACTION_PASTE) }.getOrDefault(false)) {
            return true
        }

        // Některá pole vložení ze schránky neumí - přepíšeme jejich obsah s textem na pozici kurzoru.
        val end = node.textSelectionEnd.takeIf { it in cursor..existing.length } ?: cursor
        val combined = existing.substring(0, cursor) + piece + existing.substring(end)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, combined)
        }
        if (!runCatching { node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)) {
            return false
        }
        // Kurzor za vložený text.
        val caret = cursor + piece.length
        val sel = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
        }
        runCatching { node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel) }
        return true
    }

    // ---------------------------------------------------------------- foreground služba pro mikrofon

    private fun startRecordingForeground() {
        runCatching {
            ContextCompat.startForegroundService(this, Intent(this, BubbleRecordingService::class.java))
        }.onFailure { Log.w(TAG, "Foreground služba pro mikrofon nešla spustit", it) }
    }

    private fun stopRecordingForeground() {
        runCatching { stopService(Intent(this, BubbleRecordingService::class.java)) }
    }

    // ---------------------------------------------------------------- pomocné

    private fun toast(message: String) {
        scope.launch { Toast.makeText(this@BubbleService, message, Toast.LENGTH_SHORT).show() }
    }

    /**
     * Chyba bubliny: hláška + oznámení s důvodem. Samsung hlášky ze služby Přístupnosti
     * často neukáže, oznámení zůstane vidět (zmizí samo po minutě).
     */
    private fun report(message: String) {
        toast(message)
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(ERROR_CHANNEL_ID, "Chyby bubliny", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val notification = NotificationCompat.Builder(this, ERROR_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle("Whisper++ bublina")
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setAutoCancel(true)
                .setSilent(true)
                .setTimeoutAfter(ERROR_NOTIFICATION_MS)
                .build()
            manager.notify(ERROR_NOTIFICATION_ID, notification)
        }.onFailure { Log.w(TAG, "Oznámení o chybě nešlo zobrazit", it) }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private companion object {
        const val TAG = "WhisperBubble"
        const val PREFS = "bubble"
        /** Nové klíče - staré x/y se ignorují (mohla v nich zůstat pozice vlevo nahoře). */
        const val KEY_RIGHT = "pos_right"
        const val KEY_Y_FRACTION = "pos_y_fraction"
        const val DEFAULT_Y_FRACTION = 0.45f
        const val BUBBLE_DP = 56
        const val MIGRATIONS_WAIT_MS = 3_000L
        const val SYSTEM_UI = "com.android.systemui"
        const val PULSE_DP = 10
        const val DONE_MS = 700L
        const val ERROR_MS = 1_500L
        const val EDGE_GAP_DP = 4
        const val SNAP_MS = 220L
        const val ERROR_CHANNEL_ID = "bubble_errors"
        const val ERROR_NOTIFICATION_ID = 4712
        const val ERROR_NOTIFICATION_MS = 60_000L
        /** Od jaké rychlosti prstu (dp/s) se puštění bere jako hod. */
        const val FLING_MIN_DP_S = 900
        /** Jak daleko svisle bublina setrvačností doletí (s rychlosti). */
        const val FLING_PROJECT_S = 0.25f
        const val FLING_MS = 380L
        const val INSERT_ATTEMPTS = 4
        const val INSERT_RETRY_MS = 150L
    }
}
