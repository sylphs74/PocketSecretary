package io.github.sylphs74.pocketsecretary

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.sylphs74.pocketsecretary.mascot.MascotBus
import io.github.sylphs74.pocketsecretary.ui.AiSettingsScreen
import io.github.sylphs74.pocketsecretary.ui.NotifyScreen
import io.github.sylphs74.pocketsecretary.ui.AiResultsScreen
import io.github.sylphs74.pocketsecretary.ui.ConnectorsScreen
import io.github.sylphs74.pocketsecretary.ui.McpMarketScreen
import io.github.sylphs74.pocketsecretary.ui.ScheduleEditorScreen
import io.github.sylphs74.pocketsecretary.ui.ScheduleListScreen
import kotlinx.coroutines.launch
import io.github.sylphs74.pocketsecretary.ui.AppThemed
import io.github.sylphs74.pocketsecretary.ui.DisplayScreen
import io.github.sylphs74.pocketsecretary.ui.FontsScreen
import io.github.sylphs74.pocketsecretary.ui.GameAppsScreen
import io.github.sylphs74.pocketsecretary.ui.HomeScreen
import io.github.sylphs74.pocketsecretary.ui.MascotEditorScreen
import io.github.sylphs74.pocketsecretary.ui.MascotListScreen
import io.github.sylphs74.pocketsecretary.ui.SettingsViewModel
import io.github.sylphs74.pocketsecretary.ui.ThemeScreen
import io.github.sylphs74.pocketsecretary.ui.VoiceSettingsScreen
import io.github.sylphs74.pocketsecretary.ui.VsCodeThemesScreen
import io.github.sylphs74.pocketsecretary.ui.WorkAppsScreen

class MainActivity : ComponentActivity() {
    private val vm: SettingsViewModel by viewModels()
    /** 外から開く画面（ログイン後に連携画面へ戻るときなど）。 */
    private val openRoute = androidx.compose.runtime.mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openRoute.value = intent?.getStringExtra("open")
        // バックアップから復元して再起動したときは、常駐を再開する
        if (intent?.getBooleanExtra("after_restore", false) == true) {
            lifecycleScope.launch {
                val app = (application as PocketSecretaryApp).container
                if (app.settings.current().serviceEnabled) runCatching { io.github.sylphs74.pocketsecretary.overlay.MascotService.start(this@MainActivity) }
            }
        }
        lifecycleScope.launch { MascotBus.exit.collect { finishAndRemoveTask() } }
        setContent {
            AppThemed { _ ->
                val nav = rememberNavController()
                val route = openRoute.value
                androidx.compose.runtime.LaunchedEffect(route) {
                    if (route != null) {
                        nav.navigate(route) { launchSingleTop = true }
                        openRoute.value = null
                    }
                }
                val back: () -> Unit = { nav.popBackStack() }
                NavHost(nav, startDestination = "home") {
                    composable("home") { HomeScreen(vm, onNavigate = { nav.navigate(it) }) }
                    composable("mascots") { MascotListScreen(vm, onEdit = { id -> nav.navigate("mascot/$id") }, onStore = { nav.navigate("store") }, onBack = back) }
                    composable("store") {
                        io.github.sylphs74.pocketsecretary.ui.CharacterStoreScreen(vm, onCreated = { id -> nav.popBackStack(); nav.navigate("mascot/$id") }, onBack = back)
                    }
                    composable("mascot/{id}") { entry ->
                        MascotEditorScreen(vm, entry.arguments?.getString("id").orEmpty(), onBack = back, onConnectors = { nav.navigate("ai-connectors") })
                    }
                    composable("ai") { AiSettingsScreen(vm, onBack = back) }
                    composable("usage") { io.github.sylphs74.pocketsecretary.ui.UsageScreen(onBack = back) }
                    composable("permissions") { io.github.sylphs74.pocketsecretary.ui.PermissionsScreen(onBack = back) }
                    composable("voice") { VoiceSettingsScreen(vm, onBack = back) }
                    composable("display") {
                        DisplayScreen(vm, onWorkApps = { nav.navigate("workapps") }, onGameApps = { nav.navigate("gameapps") }, onBack = back)
                    }
                    composable("gameapps") { GameAppsScreen(vm, onBack = back) }
                    composable("workapps") { WorkAppsScreen(vm, onBack = back) }
                    composable("theme") { ThemeScreen(vm, onBrowseVsCode = { nav.navigate("vscode") }, onBack = back) }
                    composable("vscode") { VsCodeThemesScreen(vm, onBack = back) }
                    composable("fonts") { FontsScreen(vm, onBack = back) }
                    composable("notify") { NotifyScreen(vm, onBack = back) }
                    composable("schedules") {
                        ScheduleListScreen(vm, onEdit = { nav.navigate("schedule/$it") }, onAiResults = { nav.navigate("airesults") }, onBack = back)
                    }
                    composable("schedule/{id}") { entry -> ScheduleEditorScreen(vm, entry.arguments?.getString("id").orEmpty(), onBack = back) }
                    composable("airesults") { AiResultsScreen(vm, onBack = back) }
                    composable("connectors") { ConnectorsScreen(vm, onMarket = { nav.navigate("market") }, onBack = back) }
                    composable("market") { McpMarketScreen(vm, onBack = back) }
                    composable("ai-connectors") { io.github.sylphs74.pocketsecretary.ui.AiConnectorsScreen(vm, onBack = back) }
                    composable("commute") { io.github.sylphs74.pocketsecretary.ui.CommuteScreen(vm, onBack = back) }
                    composable("backup") { io.github.sylphs74.pocketsecretary.ui.BackupScreen(vm, onBack = back) }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("open")?.let { openRoute.value = it }
    }
}
