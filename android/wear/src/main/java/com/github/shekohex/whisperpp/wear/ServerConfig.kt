package com.github.shekohex.whisperpp.wear

import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Adresa a token diktafonu. Hodinky si je vyžádají od appky Whisper++ ve spárovaném telefonu. */
data class ServerConfig(val url: String, val token: String) {

    companion object {
        /** Stejná cesta je v appce telefonu (WatchConfigService). */
        private const val PATH = "/hodinky/nastaveni"
        private const val TAG = "WatchNote"
        private const val PREFS = "server"
        private const val KEY_URL = "url"
        private const val KEY_TOKEN = "token"
        private const val NODES_TIMEOUT_S = 10L
        private const val REQUEST_TIMEOUT_S = 25L

        private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        fun stored(context: Context): ServerConfig? {
            val prefs = prefs(context)
            return ServerConfig(
                url = prefs.getString(KEY_URL, null) ?: return null,
                token = prefs.getString(KEY_TOKEN, null) ?: return null,
            )
        }

        fun store(context: Context, config: ServerConfig) {
            prefs(context).edit().putString(KEY_URL, config.url).putString(KEY_TOKEN, config.token).apply()
        }

        /** Blokující, mimo hlavní vlákno. Null, když telefon není poblízku nebo nic nedal. */
        fun requestFromPhone(context: Context): ServerConfig? {
            val nodes = try {
                Tasks.await(Wearable.getNodeClient(context).connectedNodes, NODES_TIMEOUT_S, TimeUnit.SECONDS)
            } catch (e: Exception) {
                Log.w(TAG, "Nejde zjistit spárovaný telefon", e)
                return null
            }
            for (node in nodes) {
                try {
                    val request = Wearable.getMessageClient(context).sendRequest(node.id, PATH, ByteArray(0))
                    val config = parse(Tasks.await(request, REQUEST_TIMEOUT_S, TimeUnit.SECONDS))
                    if (config != null) {
                        store(context, config)
                        return config
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Telefon neposlal nastavení", e)
                }
            }
            return null
        }

        internal fun parse(data: ByteArray?): ServerConfig? {
            if (data == null || data.isEmpty()) return null
            val json = JSONObject(String(data))
            val url = json.optString(KEY_URL)
            val token = json.optString(KEY_TOKEN)
            return if (url.startsWith("https://") && token.isNotBlank()) ServerConfig(url, token) else null
        }
    }
}
