package com.github.shekohex.whisperpp.notes

import android.content.Context
import com.github.shekohex.whisperpp.app.appContainer
import com.github.shekohex.whisperpp.data.RuntimeConfigLoader
import com.github.shekohex.whisperpp.data.ServiceProvider
import com.github.shekohex.whisperpp.ime.SttRequestFactory
import com.github.shekohex.whisperpp.ime.SttTranscriber
import kotlinx.coroutines.flow.first
import java.io.File

private const val MIGRATIONS_WAIT_MS = 3_000L

/** Nastavení platné pro přepis mimo klávesnici. */
internal suspend fun loadSettings(context: Context, targetPackage: String?): RuntimeConfigLoader.Snapshot {
    val container = context.appContainer
    container.awaitMigrations(MIGRATIONS_WAIT_MS)
    return RuntimeConfigLoader(
        dataStore = container.settingsDataStore,
        repository = container.settingsRepository,
        hasCredential = { !container.secretsStore.getProviderApiKey(it).isNullOrBlank() },
    ).load(targetPackage)
}

/**
 * Přepis nahrávky mimo klávesnici (bublina, hlasové poznámky) podle nastavení v appce.
 * [adapt] smí poskytovatele před odesláním upravit (např. adresu).
 */
internal suspend fun transcribeWithSettings(
    context: Context,
    file: File,
    targetPackage: String?,
    adapt: (ServiceProvider) -> ServiceProvider = { it },
): String {
    val container = context.appContainer
    val snapshot = loadSettings(context, targetPackage)
    val provider = snapshot.provider(snapshot.effective.sttProviderId)
        ?: error("není vybraný poskytovatel přepisu (nastav ho v appce)")
    val stt = SttTranscriber(context, container.providerFactory)
    val request = SttRequestFactory(
        scriptConversion = stt::scriptConversion,
        audioMediaType = SttTranscriber.MEDIA_TYPE_WAV,
        vocabulary = { container.dictionaryRepository.vocabulary.first() },
    ).create(snapshot.prefs, adapt(provider), snapshot.effective.sttModelId, snapshot.mode.languageCode)
    return stt.transcribe(file, request).getOrThrow().trim()
}
