package io.github.sylphs74.pocketsecretary.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context) {

    private object K {
        val provider = stringPreferencesKey("provider")
        fun model(p: Provider) = stringPreferencesKey("model_${p.name}")
        fun apiKey(p: Provider) = stringPreferencesKey("api_key_enc_${p.name}")
        val customBaseUrl = stringPreferencesKey("custom_base_url")
        val allowActions = booleanPreferencesKey("allow_actions")
        val historyTurns = intPreferencesKey("history_turns")
        val sharedHistory = booleanPreferencesKey("shared_history")
        val scheduleProvider = stringPreferencesKey("schedule_provider")
        val scheduleModel = stringPreferencesKey("schedule_model")
        val exactLocation = booleanPreferencesKey("exact_location")
        val imageProvider = stringPreferencesKey("image_provider")
        val openAiImageModel = stringPreferencesKey("openai_image_model")
        val geminiImageModel = stringPreferencesKey("gemini_image_model")
        val inputMode = stringPreferencesKey("input_mode")
        val replyMode = stringPreferencesKey("reply_mode")
        val sttEngine = stringPreferencesKey("stt_engine")
        val ttsEngine = stringPreferencesKey("tts_engine")
        val sttModel = stringPreferencesKey("stt_model")
        val ttsModel = stringPreferencesKey("tts_model")
        val ttsVoice = stringPreferencesKey("tts_voice")
        val ttsInstructions = stringPreferencesKey("tts_instructions")
        val androidTtsRate = floatPreferencesKey("android_tts_rate")
        val androidTtsPitch = floatPreferencesKey("android_tts_pitch")
        val serviceEnabled = booleanPreferencesKey("service_enabled")
        val autoStart = booleanPreferencesKey("auto_start")
        val notifyReport = booleanPreferencesKey("notify_report")
        val notifyExcluded = stringSetPreferencesKey("notify_excluded")
        val notifyImportant = stringSetPreferencesKey("notify_important")
        val notifySilent = stringSetPreferencesKey("notify_silent")
        val reportStart = intPreferencesKey("report_start_min")
        val reportEnd = intPreferencesKey("report_end_min")
        val displayMode = stringPreferencesKey("display_mode")
        val mascotSize = intPreferencesKey("mascot_size")
        val onlyOnHome = booleanPreferencesKey("only_on_home")
        val bubbleSeconds = intPreferencesKey("bubble_seconds")
        val activeMascot = stringPreferencesKey("active_mascot")
        val useUsageStats = booleanPreferencesKey("use_usage_stats")
        val useThermal = booleanPreferencesKey("use_thermal")
        val nightStart = intPreferencesKey("night_start")
        val nightEnd = intPreferencesKey("night_end")
        val lowBattery = intPreferencesKey("low_battery")
        val workPackages = stringSetPreferencesKey("work_packages")
        val hideInGames = booleanPreferencesKey("hide_in_games")
        val gamePackages = stringSetPreferencesKey("game_packages")
        val themeMode = stringPreferencesKey("theme_mode")
        val palette = stringPreferencesKey("palette")
        val pureBlack = booleanPreferencesKey("pure_black")
        val vscodeTheme = stringPreferencesKey("vscode_theme")
        val uiFont = stringPreferencesKey("ui_font")
        val chatFont = stringPreferencesKey("chat_font")
        val chatScale = floatPreferencesKey("chat_scale")
    }

    private inline fun <reified E : Enum<E>> Preferences.enum(key: Preferences.Key<String>, def: E): E =
        this[key]?.let { v -> runCatching { enumValueOf<E>(v) }.getOrNull() } ?: def

    val settings: Flow<AppSettings> = context.dataStore.data.map { p -> read(p) }

    suspend fun current(): AppSettings = settings.first()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { p ->
            val old = read(p)
            val new = transform(old)
            if (new != old) write(p, new, old)
        }
    }

    // ---- バックアップ用 ----

    /**
     * 設定を JSON にする（API キーは含めない。キーは端末の鍵で暗号化されていて、ほかの端末では使えないため）。
     * 値は型ごとに {"t":"s|i|b|f|l|ss","v":…} で表す。
     */
    suspend fun exportPrefs(): org.json.JSONObject {
        val out = org.json.JSONObject()
        for ((k, v) in context.dataStore.data.first().asMap()) {
            if (k.name.startsWith("api_key_enc_")) continue
            val o = when (v) {
                is String -> org.json.JSONObject().put("t", "s").put("v", v)
                is Int -> org.json.JSONObject().put("t", "i").put("v", v)
                is Boolean -> org.json.JSONObject().put("t", "b").put("v", v)
                is Float -> org.json.JSONObject().put("t", "f").put("v", v.toDouble())
                is Long -> org.json.JSONObject().put("t", "l").put("v", v)
                is Set<*> -> org.json.JSONObject().put("t", "ss").put("v", org.json.JSONArray(v.map { it.toString() }))
                else -> continue
            }
            out.put(k.name, o)
        }
        return out
    }

    /** バックアップの設定を書き戻す（1 回の書き込みでまとめて反映）。apiKeys があれば、この端末の鍵で暗号化し直して保存する。 */
    suspend fun importPrefs(o: org.json.JSONObject, apiKeys: Map<Provider, String>?, activeMascot: String?) {
        context.dataStore.edit { p ->
            for (name in o.keys()) {
                if (name.startsWith("api_key_enc_") || name.length > 64) continue
                val e = o.optJSONObject(name) ?: continue
                when (e.optString("t")) {
                    "s" -> p[stringPreferencesKey(name)] = e.optString("v").take(20_000)
                    "i" -> p[intPreferencesKey(name)] = e.optInt("v")
                    "b" -> p[booleanPreferencesKey(name)] = e.optBoolean("v")
                    "f" -> p[floatPreferencesKey(name)] = e.optDouble("v").toFloat()
                    "l" -> p[androidx.datastore.preferences.core.longPreferencesKey(name)] = e.optLong("v")
                    "ss" -> e.optJSONArray("v")?.let { a -> p[stringSetPreferencesKey(name)] = (0 until minOf(a.length(), 2000)).map { a.optString(it) }.toSet() }
                }
            }
            apiKeys?.forEach { (prov, key) -> if (key.isNotBlank()) p[K.apiKey(prov)] = SecretBox.encrypt(key) }
            if (activeMascot != null) p[K.activeMascot] = activeMascot
        }
    }

    private fun read(p: Preferences): AppSettings {
        val d = AppSettings()
        return AppSettings(
            provider = p.enum(K.provider, d.provider),
            models = Provider.entries.associateWith { p[K.model(it)].orEmpty() }.filterValues { it.isNotBlank() },
            apiKeys = Provider.entries.associateWith { SecretBox.decrypt(p[K.apiKey(it)]) }.filterValues { it.isNotEmpty() },
            customBaseUrl = p[K.customBaseUrl] ?: d.customBaseUrl,
            allowActions = p[K.allowActions] ?: d.allowActions,
            historyTurns = p[K.historyTurns] ?: d.historyTurns,
            sharedHistory = p[K.sharedHistory] ?: d.sharedHistory,
            scheduleProvider = p[K.scheduleProvider] ?: d.scheduleProvider,
            scheduleModel = p[K.scheduleModel] ?: d.scheduleModel,
            exactLocation = p[K.exactLocation] ?: d.exactLocation,
            imageProvider = p.enum(K.imageProvider, d.imageProvider),
            openAiImageModel = p[K.openAiImageModel] ?: d.openAiImageModel,
            geminiImageModel = p[K.geminiImageModel] ?: d.geminiImageModel,
            inputMode = p.enum(K.inputMode, d.inputMode),
            replyMode = p.enum(K.replyMode, d.replyMode),
            sttEngine = p.enum(K.sttEngine, d.sttEngine),
            ttsEngine = p.enum(K.ttsEngine, d.ttsEngine),
            sttModel = p[K.sttModel] ?: d.sttModel,
            ttsModel = p[K.ttsModel] ?: d.ttsModel,
            ttsVoice = p[K.ttsVoice] ?: d.ttsVoice,
            ttsInstructions = p[K.ttsInstructions] ?: d.ttsInstructions,
            androidTtsRate = p[K.androidTtsRate] ?: d.androidTtsRate,
            androidTtsPitch = p[K.androidTtsPitch] ?: d.androidTtsPitch,
            serviceEnabled = p[K.serviceEnabled] ?: d.serviceEnabled,
            autoStart = p[K.autoStart] ?: d.autoStart,
            notifyReport = p[K.notifyReport] ?: d.notifyReport,
            notifyExcluded = p[K.notifyExcluded] ?: d.notifyExcluded,
            notifyImportant = p[K.notifyImportant] ?: d.notifyImportant,
            notifySilent = p[K.notifySilent] ?: d.notifySilent,
            reportStartMin = p[K.reportStart] ?: d.reportStartMin,
            reportEndMin = p[K.reportEnd] ?: d.reportEndMin,
            displayMode = p.enum(K.displayMode, d.displayMode),
            mascotSizeDp = p[K.mascotSize] ?: d.mascotSizeDp,
            onlyOnHome = p[K.onlyOnHome] ?: d.onlyOnHome,
            bubbleSeconds = p[K.bubbleSeconds] ?: d.bubbleSeconds,
            activeMascotId = p[K.activeMascot] ?: d.activeMascotId,
            useUsageStats = p[K.useUsageStats] ?: d.useUsageStats,
            useThermal = p[K.useThermal] ?: d.useThermal,
            nightStart = p[K.nightStart] ?: d.nightStart,
            nightEnd = p[K.nightEnd] ?: d.nightEnd,
            lowBattery = p[K.lowBattery] ?: d.lowBattery,
            workPackages = p[K.workPackages] ?: d.workPackages,
            hideInGames = p[K.hideInGames] ?: d.hideInGames,
            gamePackages = p[K.gamePackages] ?: d.gamePackages,
            themeMode = p.enum(K.themeMode, d.themeMode),
            palette = p.enum(K.palette, d.palette),
            pureBlack = p[K.pureBlack] ?: d.pureBlack,
            vscodeThemeId = p[K.vscodeTheme] ?: d.vscodeThemeId,
            uiFontId = p[K.uiFont] ?: d.uiFontId,
            chatFontId = p[K.chatFont] ?: d.chatFontId,
            chatScale = p[K.chatScale] ?: d.chatScale,
        )
    }

    private fun write(p: MutablePreferences, s: AppSettings, old: AppSettings) {
        p[K.provider] = s.provider.name
        for (prov in Provider.entries) {
            p[K.model(prov)] = s.models[prov].orEmpty()
            // 秘密情報は変わったときだけ暗号化し直す
            if (s.keyFor(prov) != old.keyFor(prov)) p[K.apiKey(prov)] = SecretBox.encrypt(s.keyFor(prov))
        }
        p[K.customBaseUrl] = s.customBaseUrl
        p[K.allowActions] = s.allowActions
        p[K.historyTurns] = s.historyTurns
        p[K.sharedHistory] = s.sharedHistory
        p[K.scheduleProvider] = s.scheduleProvider
        p[K.scheduleModel] = s.scheduleModel
        p[K.exactLocation] = s.exactLocation
        p[K.imageProvider] = s.imageProvider.name
        p[K.openAiImageModel] = s.openAiImageModel
        p[K.geminiImageModel] = s.geminiImageModel
        p[K.inputMode] = s.inputMode.name
        p[K.replyMode] = s.replyMode.name
        p[K.sttEngine] = s.sttEngine.name
        p[K.ttsEngine] = s.ttsEngine.name
        p[K.sttModel] = s.sttModel
        p[K.ttsModel] = s.ttsModel
        p[K.ttsVoice] = s.ttsVoice
        p[K.ttsInstructions] = s.ttsInstructions
        p[K.androidTtsRate] = s.androidTtsRate
        p[K.androidTtsPitch] = s.androidTtsPitch
        p[K.serviceEnabled] = s.serviceEnabled
        p[K.autoStart] = s.autoStart
        p[K.notifyReport] = s.notifyReport
        p[K.notifyExcluded] = s.notifyExcluded
        p[K.notifyImportant] = s.notifyImportant
        p[K.notifySilent] = s.notifySilent
        p[K.reportStart] = s.reportStartMin
        p[K.reportEnd] = s.reportEndMin
        p[K.displayMode] = s.displayMode.name
        p[K.mascotSize] = s.mascotSizeDp
        p[K.onlyOnHome] = s.onlyOnHome
        p[K.bubbleSeconds] = s.bubbleSeconds
        p[K.activeMascot] = s.activeMascotId
        p[K.useUsageStats] = s.useUsageStats
        p[K.useThermal] = s.useThermal
        p[K.nightStart] = s.nightStart
        p[K.nightEnd] = s.nightEnd
        p[K.lowBattery] = s.lowBattery
        p[K.workPackages] = s.workPackages
        p[K.hideInGames] = s.hideInGames
        p[K.gamePackages] = s.gamePackages
        p[K.themeMode] = s.themeMode.name
        p[K.palette] = s.palette.name
        p[K.pureBlack] = s.pureBlack
        p[K.vscodeTheme] = s.vscodeThemeId
        p[K.uiFont] = s.uiFontId
        p[K.chatFont] = s.chatFontId
        p[K.chatScale] = s.chatScale
    }
}
