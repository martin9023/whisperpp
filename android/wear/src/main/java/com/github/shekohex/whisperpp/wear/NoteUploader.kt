package com.github.shekohex.whisperpp.wear

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Posílá nahrávky na diktafon. Z hodinek se mažou až po potvrzení serverem. */
object NoteUploader {
    private const val TAG = "WatchNote"
    private const val WIFI_WAIT_S = 25L
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 120_000
    private const val PREFS = "odesilani"
    private const val KEY_ERROR = "chyba"

    class HttpException(val code: Int) : IOException("HTTP $code")

    private val executor = Executors.newSingleThreadExecutor { Thread(it, "NoteUpload") }
    private val main = Handler(Looper.getMainLooper())

    /** Mění se jen na hlavním vlákně. */
    var isUploading = false
        private set

    /** Po nahrání: odeslat hned, a kdyby to nevyšlo, nechat to na [UploadJob]. Z hlavního vlákna. */
    fun uploadNow(context: Context) {
        val app = context.applicationContext
        isUploading = true
        UploadJob.schedule(app)
        executor.execute {
            val done = guarded { withNetwork(app) { network -> drain(app, network) } ?: false }
            main.post {
                isUploading = false
                if (done && NoteFiles.of(app).pending().isEmpty()) UploadJob.cancel(app)
                NoteService.stopIfIdle()
            }
        }
    }

    /** Odeslání z plánovače, síť už je k dispozici. */
    fun uploadFromJob(context: Context, onDone: (done: Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute { onDone(guarded { drain(app, network = null) }) }
    }

    /** Hned po instalaci si říct telefonu o nastavení, dokud je poblízku. */
    fun prepare(context: Context) {
        val app = context.applicationContext
        executor.execute { if (ServerConfig.stored(app) == null) ServerConfig.requestFromPhone(app) }
    }

    /** Nečekaná chyba nesmí shodit appku - třeba uprostřed dalšího nahrávání. */
    private fun guarded(block: () -> Boolean): Boolean = try {
        block()
    } catch (e: Exception) {
        Log.e(TAG, "Odesílání selhalo", e)
        false
    }

    /** Proč poslední odeslání nevyšlo, pro obrazovku hodinek. */
    fun lastError(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ERROR, null)

    private fun setError(context: Context, message: String?) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ERROR, message).apply()

    /** Vrací true, když ve frontě nic nezbylo. */
    internal fun drain(context: Context, network: Network?): Boolean {
        val files = NoteFiles.of(context)
        files.recoverInterrupted(NoteRecorder.activePart)
        val notes = files.pending()
        if (notes.isEmpty()) return true
        var config = ServerConfig.stored(context) ?: ServerConfig.requestFromPhone(context)
        if (config == null) {
            setError(context, context.getString(R.string.error_phone))
            return false
        }
        var allSent = true
        var askedPhone = false
        for (note in notes) {
            try {
                try {
                    send(config!!, note, network)
                } catch (e: HttpException) {
                    // Token se v telefonu mohl změnit - zkusit ho jednou vzít znovu.
                    if (e.code != HttpURLConnection.HTTP_UNAUTHORIZED || askedPhone) throw e
                    askedPhone = true
                    config = ServerConfig.requestFromPhone(context) ?: throw e
                    send(config, note, network)
                }
                note.file.delete()
            } catch (e: HttpException) {
                Log.w(TAG, "Server poznámku nepřijal", e)
                setError(
                    context,
                    if (e.code == HttpURLConnection.HTTP_UNAUTHORIZED) context.getString(R.string.error_phone)
                    else context.getString(R.string.error_server, e.code),
                )
                allSent = false // jedna vadná nesmí zdržet ostatní
            } catch (e: IOException) {
                Log.w(TAG, "Odeslání se nepovedlo", e)
                setError(context, context.getString(R.string.error_offline))
                return false
            }
        }
        if (allSent) setError(context, null)
        return allSent
    }

    internal fun send(config: ServerConfig, note: NoteFiles.Note, network: Network?) {
        val url = URL(
            Uri.parse(config.url).buildUpon()
                .appendQueryParameter("poznamka", note.id)
                .appendQueryParameter("cas", note.recordedAtMs.toString())
                .build().toString()
        )
        val boundary = "poznamka-${UUID.randomUUID()}"
        val head = ("--$boundary\r\nContent-Disposition: form-data; name=\"response_format\"\r\n\r\ntext\r\n" +
            "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"poznamka.wav\"\r\n" +
            "Content-Type: audio/wav\r\n\r\n").toByteArray()
        val tail = "\r\n--$boundary--\r\n".toByteArray()

        val connection = (network?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.instanceFollowRedirects = false // token nesmí odejít na jinou adresu
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setFixedLengthStreamingMode(head.size + note.file.length() + tail.size)
            connection.setRequestProperty("Authorization", "Bearer ${config.token}")
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            connection.setRequestProperty("User-Agent", userAgent())
            connection.outputStream.use { out ->
                out.write(head)
                note.file.inputStream().use { it.copyTo(out) }
                out.write(tail)
            }
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw HttpException(code)
            connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    private fun userAgent(): String {
        val start = NoteRecorder.lastStartMs?.let { " (start $it ms)" }.orEmpty()
        return "WhisperPP-hodinky/${BuildConfig.VERSION_NAME}$start"
    }

    /** Spustí [block] na aktuální síti (i přes telefon), jinak si vyžádá Wi-Fi. Null, když síť není. */
    private fun <T> withNetwork(context: Context, block: (Network?) -> T): T? {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val active = manager.getNetworkCapabilities(manager.activeNetwork)
        if (active?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) return block(null)

        var wifi: Network? = null
        val ready = CountDownLatch(1)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifi = network
                ready.countDown()
            }

            override fun onUnavailable() = ready.countDown()
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        return try {
            manager.requestNetwork(request, callback, TimeUnit.SECONDS.toMillis(WIFI_WAIT_S).toInt())
            ready.await(WIFI_WAIT_S + 1, TimeUnit.SECONDS)
            val network = wifi
            if (network == null) {
                setError(context, context.getString(R.string.error_offline))
                null
            } else {
                block(network)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Wi-Fi si nejde vyžádat", e)
            null
        } finally {
            runCatching { manager.unregisterNetworkCallback(callback) }
        }
    }
}
