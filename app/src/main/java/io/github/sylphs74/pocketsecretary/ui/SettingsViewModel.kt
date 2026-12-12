package io.github.sylphs74.pocketsecretary.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.sylphs74.pocketsecretary.PocketSecretaryApp
import io.github.sylphs74.pocketsecretary.data.AppSettings
import io.github.sylphs74.pocketsecretary.data.FontIds
import io.github.sylphs74.pocketsecretary.data.Palette
import io.github.sylphs74.pocketsecretary.data.Provider
import io.github.sylphs74.pocketsecretary.fonts.FontEntry
import io.github.sylphs74.pocketsecretary.image.Imaging
import io.github.sylphs74.pocketsecretary.llm.ChatClients
import io.github.sylphs74.pocketsecretary.llm.Turn
import io.github.sylphs74.pocketsecretary.mascot.Mascot
import io.github.sylphs74.pocketsecretary.overlay.MascotService
import io.github.sylphs74.pocketsecretary.theme.vscode.OvsxEntry
import io.github.sylphs74.pocketsecretary.theme.vscode.VsTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    val c = (app as PocketSecretaryApp).container

    val settings: StateFlow<AppSettings?> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val message = MutableStateFlow<String?>(null)

    fun update(f: (AppSettings) -> AppSettings) {
        viewModelScope.launch { c.settings.update(f) }
    }

    // ---- 常駐 ----
    fun setServiceEnabled(on: Boolean) {
        viewModelScope.launch {
            c.settings.update { it.copy(serviceEnabled = on) }
            val ctx = getApplication<Application>()
            if (on) runCatching { MascotService.start(ctx) }.onFailure { message.value = "起動に失敗: ${it.message}" }
            else MascotService.stop(ctx)
        }
    }

    // ---- AI ----
    val modelList = MutableStateFlow<Pair<Provider, List<String>>?>(null)
    val loadingModels = MutableStateFlow(false)

    fun fetchModels(p: Provider) {
        val s = settings.value ?: return
        viewModelScope.launch {
            loadingModels.value = true
            runCatching { ChatClients.create(s, p).listModels() }
                .onSuccess { if (it.isEmpty()) message.value = "モデル一覧を取得できませんでした（手入力してください）" else modelList.value = p to it }
                .onFailure { message.value = "モデル一覧の取得に失敗: ${it.message}" }
            loadingModels.value = false
        }
    }

    val testing = MutableStateFlow(false)

    fun testChat() {
        val s = settings.value ?: return
        viewModelScope.launch {
            testing.value = true
            // 常駐中のポケットセクレタリーの接続先で試す（会話には残さない）
            val ses = runCatching { c.assistant.session() }.getOrNull()
            runCatching {
                val a = ses?.adapter ?: c.composition.adapter(null, s)
                a.complete("一言で元気に挨拶してください。", listOf(Turn("user", "こんにちは")))
            }
                .onSuccess { message.value = "${ses?.adapter?.label ?: s.provider.label}: ${it.text.take(80)}" }
                .onFailure { message.value = "接続に失敗: ${it.message}" }
            testing.value = false
        }
    }

    fun testSpeech() {
        val s = settings.value ?: return
        c.scope.launch {
            runCatching { c.speech.speak("こんにちは。読み上げのテストです。今日もよろしくお願いします。", s) }
                .onFailure { if (it !is CancellationException) message.value = "読み上げに失敗: ${it.message}" }
        }
    }

    // ---- ポケットセクレタリー ----
    // ---- キャラクターストア（Openverse の CC0・パブリックドメインの画像） ----
    val storeResults = MutableStateFlow<List<io.github.sylphs74.pocketsecretary.store.StoreItem>>(emptyList())
    val storeLoading = MutableStateFlow(false)
    val storeImporting = MutableStateFlow<String?>(null)
    private var storeJob: kotlinx.coroutines.Job? = null
    private var storeQuery = ""
    private var storePage = 1
    /** 続きがありそうか（前の検索で 1 ページ分そろって返ってきた）。 */
    val storeHasMore = MutableStateFlow(false)

    fun searchStore(query: String, more: Boolean = false) {
        storeJob?.cancel()
        if (!more) { storeQuery = query; storePage = 1 } else storePage++
        val page = storePage
        storeJob = viewModelScope.launch {
            storeLoading.value = true
            runCatching { c.store.search(storeQuery, page) }
                .onSuccess {
                    storeResults.value = if (more) (storeResults.value + it).distinctBy { i -> i.id } else it
                    storeHasMore.value = it.size >= io.github.sylphs74.pocketsecretary.store.CharacterStore.PAGE_SIZE / 2
                    if (storeResults.value.isEmpty()) message.value = "見つかりませんでした"
                }
                .onFailure { if (it !is CancellationException) message.value = "検索に失敗: ${it.message}" }
            storeLoading.value = false
        }
    }

    /** ストアの画像から新しいポケットセクレタリーを作る（出典を残す）。 */
    fun importFromStore(item: io.github.sylphs74.pocketsecretary.store.StoreItem, onCreated: (String) -> Unit) {
        if (storeImporting.value != null) return
        viewModelScope.launch {
            storeImporting.value = item.id
            runCatching {
                val uri = c.store.download(item)
                c.mascots.create("Secretary", uri, credit = item.credit)
            }.onSuccess { m ->
                if (settings.value?.activeMascotId.isNullOrBlank()) update { it.copy(activeMascotId = m.id) }
                onCreated(m.id)
            }.onFailure { if (it !is CancellationException) message.value = "取り込めませんでした: ${it.message}" }
            storeImporting.value = null
        }
    }

    /** 3D モデル（VRM・GLB）を描いているところ。 */
    val modelImporting = MutableStateFlow(false)

    /** 3D モデル（VRM・GLB）から作る：正面の全身の画像を描き、それを元画像・全身画像にする（ほかのポーズは AI で作る）。 */
    fun createMascotFromModel(uri: Uri, onCreated: (String) -> Unit) {
        if (modelImporting.value) return
        viewModelScope.launch {
            modelImporting.value = true
            runCatching {
                val png = renderModel(uri)
                val m = c.mascots.create("Secretary", Uri.fromFile(png))
                // 描いた画像は背景が透明な全身の画像なので、そのまま全身画像にする
                c.generator.useSourceAsBase(m.id)
                m
            }.onSuccess { m ->
                if (settings.value?.activeMascotId.isNullOrBlank()) update { it.copy(activeMascotId = m.id) }
                onCreated(m.id)
            }.onFailure { if (it !is CancellationException) message.value = "3D モデルから作れませんでした: ${it.message}" }
            modelImporting.value = false
        }
    }

    /** 3D モデルのファイルを読み、正面の全身を描いた PNG（背景透明）にする。 */
    private suspend fun renderModel(uri: Uri): java.io.File {
        val app = getApplication<Application>()
        val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            app.contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > 200 * 1024 * 1024) throw java.io.IOException("ファイルが大きすぎます（200MB まで）")
                }
                out.toByteArray()
            } ?: throw java.io.IOException("ファイルを開けませんでした")
        }
        val bmp = io.github.sylphs74.pocketsecretary.mascot.ModelRenderer.render(bytes)
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            java.io.File(app.cacheDir, "model-render.png").also { f -> f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
        }
    }

    /** 編集中のポケットセクレタリーの画像を、3D モデル（VRM・GLB）を描いたものに替える（全身画像にもそのまま使う）。 */
    fun replaceSourceFromModel(id: String, uri: Uri) {
        if (modelImporting.value) return
        viewModelScope.launch {
            modelImporting.value = true
            runCatching {
                val png = renderModel(uri)
                c.mascots.replaceSource(id, Uri.fromFile(png))
                c.generator.useSourceAsBase(id)
            }.onFailure { if (it !is CancellationException) message.value = "3D モデルから作れませんでした: ${it.message}" }
            modelImporting.value = false
        }
    }

    fun createMascot(uri: Uri, onCreated: (String) -> Unit) {
        viewModelScope.launch {
            runCatching { c.mascots.create("Secretary", uri) }
                .onSuccess { m ->
                    if (settings.value?.activeMascotId.isNullOrBlank()) update { it.copy(activeMascotId = m.id) }
                    onCreated(m.id)
                }
                .onFailure { message.value = "画像を読み込めませんでした: ${it.message}" }
        }
    }

    fun updateMascot(id: String, f: (Mascot) -> Mascot) {
        viewModelScope.launch { c.mascots.update(id, f) }
    }

    /** 服の色をテーマに合わせる。ON にしたら服の範囲の準備を始める。 */
    fun setOutfitTheme(id: String, on: Boolean) {
        viewModelScope.launch {
            c.mascots.update(id) { it.copy(outfitTheme = on) }
            if (on) c.generator.ensureOutfitMasks(id)
        }
    }

    fun deleteMascot(id: String) {
        c.mascots.delete(id)
        update { if (it.activeMascotId == id) it.copy(activeMascotId = c.mascots.mascots.value.firstOrNull()?.id.orEmpty()) else it }
    }

    /** 自分で用意した画像を全身画像にする（動作用画像は裏で作り直す）。 */
    /** 元画像を登録し直す。終わったら、全身画像の作り直し方を選ぶために onDone を呼ぶ。 */
    fun replaceSourceImage(id: String, uri: Uri, onDone: () -> Unit) {
        viewModelScope.launch {
            runCatching { c.mascots.replaceSource(id, uri) }
                .onSuccess { onDone() }
                .onFailure { message.value = it.message ?: "画像を登録できませんでした" }
        }
    }

    fun replaceBaseImage(id: String, uri: Uri) {
        viewModelScope.launch {
            val bmp = withContext(Dispatchers.IO) { Imaging.decodeUri(getApplication<Application>(), uri, 1536) }
            if (bmp == null) message.value = "画像を読み込めませんでした"
            else c.generator.useImageAsBase(id, bmp)
        }
    }

    // ---- VS Code テーマ ----
    val vsThemes: StateFlow<List<VsTheme>> get() = c.vsThemes.themes
    val ovsxResults = MutableStateFlow<List<OvsxEntry>>(emptyList())
    val ovsxLoading = MutableStateFlow(false)
    val ovsxInstalling = MutableStateFlow<String?>(null)
    private var searchJob: Job? = null

    fun searchVsThemes(query: String) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            ovsxLoading.value = true
            runCatching { c.openVsx.search(query) }
                .onSuccess { ovsxResults.value = it; if (it.isEmpty()) message.value = "見つかりませんでした" }
                .onFailure { if (it !is CancellationException) message.value = "検索に失敗: ${it.message}" }
            ovsxLoading.value = false
        }
    }

    fun selectVsTheme(t: VsTheme) = update { it.copy(palette = Palette.VSCODE, vscodeThemeId = t.id) }

    /** 取り込んだら、現在の明暗設定に合うバリアントをすぐ適用する。 */
    private fun applyFirst(themes: List<VsTheme>, preferDark: Boolean) {
        val pick = themes.firstOrNull { it.palette.dark == preferDark } ?: themes.first()
        selectVsTheme(pick)
        message.value = "「${pick.label}」を適用しました（${themes.size} 件取り込み）"
    }

    fun installVsTheme(e: OvsxEntry, preferDark: Boolean) {
        viewModelScope.launch {
            ovsxInstalling.value = e.id
            runCatching { c.vsThemes.installVsix(c.openVsx.downloadVsix(e), e.displayName) }
                .onSuccess { applyFirst(it, preferDark) }
                .onFailure { message.value = "取り込みに失敗: ${it.message}" }
            ovsxInstalling.value = null
        }
    }

    fun importVsThemeFile(uri: Uri, preferDark: Boolean) {
        viewModelScope.launch {
            runCatching { c.vsThemes.importFile(uri) }
                .onSuccess { applyFirst(it, preferDark) }
                .onFailure { message.value = "取り込みに失敗: ${it.message}" }
        }
    }

    fun deleteVsTheme(t: VsTheme) {
        c.vsThemes.delete(t)
        update { if (it.vscodeThemeId == t.id) it.copy(palette = Palette.DYNAMIC, vscodeThemeId = "") else it }
    }

    // ---- フォント ----
    val fonts: StateFlow<List<FontEntry>> get() = c.fonts.fonts

    fun importFont(uri: Uri) {
        viewModelScope.launch {
            runCatching { c.fonts.import(uri) }
                .onSuccess { message.value = "フォント「${it.name}」を登録しました" }
                .onFailure { message.value = "登録に失敗: ${it.message}" }
        }
    }

    fun deleteFont(f: FontEntry) {
        c.fonts.delete(f)
        update {
            it.copy(
                uiFontId = if (it.uiFontId == f.id) FontIds.SYSTEM else it.uiFontId,
                chatFontId = if (it.chatFontId == f.id) FontIds.SYSTEM else it.chatFontId,
            )
        }
    }
}
