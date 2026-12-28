package com.github.shekohex.whisperpp.notes

import android.util.Log
import com.github.shekohex.whisperpp.app.appContainer
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * Appka v hodinkách si tudy vezme adresu a token diktafonu, aby se nemusely opisovat.
 * Prázdná odpověď = v telefonu není vlastní diktafon nastavený.
 */
class WatchConfigService : WearableListenerService() {

    /** Volá se na vlákně služby, ne na hlavním. */
    override fun onRequest(nodeId: String, path: String, request: ByteArray): Task<ByteArray>? {
        if (path != PATH) return null
        val answer = try {
            runBlocking { config() }
        } catch (e: Exception) {
            Log.w(TAG, "Nastavení pro hodinky nešlo načíst", e)
            null
        }
        return Tasks.forResult(answer?.toByteArray() ?: ByteArray(0))
    }

    private suspend fun config(): String? {
        val snapshot = loadSettings(this, targetPackage = null)
        val provider = snapshot.provider(snapshot.effective.sttProviderId) ?: return null
        val token = appContainer.secretsStore.getProviderApiKey(provider.id) ?: return null
        return watchConfigJson(provider.endpoint, token)
    }

    companion object {
        private const val TAG = "WhisperNote"
        /** Stejná cesta je v appce hodinek (ServerConfig). */
        private const val PATH = "/hodinky/nastaveni"

        /** Token smí do hodinek jen k vlastnímu diktafonu, ne klíč k OpenAI apod. */
        internal fun watchConfigJson(endpoint: String, token: String): String? {
            val url = endpoint.trim().trimEnd('/')
            val ownServer = url.startsWith("https://") && url.endsWith(NoteUploader.PATH_SUFFIX) &&
                !url.startsWith("https://api.")
            if (!ownServer || token.isBlank()) return null
            return JSONObject().put("url", url).put("token", token.trim()).toString()
        }
    }
}
