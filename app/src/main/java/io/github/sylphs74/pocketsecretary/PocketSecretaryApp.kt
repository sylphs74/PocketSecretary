package io.github.sylphs74.pocketsecretary

import android.app.Application
import io.github.sylphs74.pocketsecretary.browser.CredentialVault
import io.github.sylphs74.pocketsecretary.connect.Connectors
import io.github.sylphs74.pocketsecretary.data.SettingsRepository
import io.github.sylphs74.pocketsecretary.fonts.FontRepository
import io.github.sylphs74.pocketsecretary.llm.Assistant
import io.github.sylphs74.pocketsecretary.mascot.MascotGenerator
import io.github.sylphs74.pocketsecretary.mascot.MascotRepository
import io.github.sylphs74.pocketsecretary.notify.AiResultStore
import io.github.sylphs74.pocketsecretary.notify.NotificationReporter
import io.github.sylphs74.pocketsecretary.schedule.ScheduleRunner
import io.github.sylphs74.pocketsecretary.schedule.Schedules
import io.github.sylphs74.pocketsecretary.theme.vscode.OpenVsxClient
import io.github.sylphs74.pocketsecretary.theme.vscode.VsThemeRepository
import io.github.sylphs74.pocketsecretary.voice.SpeechOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class PocketSecretaryApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        io.github.sylphs74.pocketsecretary.llm.UsageMeter.init(this)
        io.github.sylphs74.pocketsecretary.mascot.OutfitTint.init(this)
        container = AppContainer(this)
    }
}

class AppContainer(app: Application) {
    /** 画面を閉じても続ける処理（応答・読み上げ・画像生成）用。 */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings = SettingsRepository(app)
    val fonts = FontRepository(app)
    val vsThemes = VsThemeRepository(app)
    val openVsx = OpenVsxClient()
    val store = io.github.sylphs74.pocketsecretary.store.CharacterStore(app)
    val mascots = MascotRepository(app)
    val generator = MascotGenerator(mascots, settings, scope)
    val speech = SpeechOutput(app)
    val aiResults = AiResultStore(app)
    val schedules = Schedules(app)
    val connectors = Connectors(app)
    val vault = CredentialVault(app)
    /** AI 接続コネクター（アプリ専用フォルダーの定義ファイル）。 */
    val aiConnectors = io.github.sylphs74.pocketsecretary.core.connector.AiConnectorRegistry(app)
    val composition = io.github.sylphs74.pocketsecretary.core.CompositionRoot(app, aiConnectors)
    val assistant = Assistant(app, settings, mascots, speech, schedules, aiResults, connectors, composition, scope)
    val reporter = NotificationReporter(settings, assistant, aiResults, scope)
    val scheduleRunner = ScheduleRunner(app, settings, mascots, assistant)
    val commute = io.github.sylphs74.pocketsecretary.commute.CommuteStore(app)
    val commutePlanner = io.github.sylphs74.pocketsecretary.commute.CommutePlanner(app)

    init {
        // 定期実行のアラームを掛け直す（アプリの更新・強制停止のあとでも動くように）
        schedules.refreshAll()
        // 通勤の案内：駅のジオフェンスを登録し直す（アプリの更新で消えるため）
        runCatching { io.github.sylphs74.pocketsecretary.commute.CommuteGeofence.refresh(app, commute.config.value) }
        // 使うポケットセクレタリーの動作用画像が足りなければ裏で作っておく
        scope.launch {
            settings.settings.map { it.activeMascotId }.distinctUntilChanged().collect { id ->
                // 常駐するキャラクターが未選択なら、いまの先頭のキャラクターに固定する（起動のたびに変わらないように）
                if (id.isBlank()) mascots.active(id)?.let { m -> settings.update { s -> s.copy(activeMascotId = m.id) } }
                mascots.active(id)?.let { generator.ensurePoses(it.id) }
            }
        }
    }
}
