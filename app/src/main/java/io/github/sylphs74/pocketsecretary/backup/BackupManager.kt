package io.github.sylphs74.pocketsecretary.backup

import android.content.Context
import android.util.Base64
import io.github.sylphs74.pocketsecretary.AppContainer
import io.github.sylphs74.pocketsecretary.browser.Credential
import io.github.sylphs74.pocketsecretary.data.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/*
 * 設定・キャラクターの手動エクスポート／インポート（端末の移行用。自動同期はしない）。
 *
 * ファイル（.pjbak）は ZIP。
 *   manifest.json … 形式・バージョン・暗号化の有無と KDF のパラメータ（暗号化しても読める）
 *   暗号化なし：中身のファイルをそのまま格納
 *   暗号化あり：payload.bin（中身の ZIP を AES-256-GCM で暗号化。manifest.json を AAD として認証）
 *
 * 中身：contents.json（目次）、settings.json、secrets.json（選んだときだけ・暗号化必須）、
 *   characters/<id>/…（人格・接続設定・画像・骨格）、schedules.json、connectors/…、looks/…（テーマ・フォント）、refs.json（会話の識別子）
 * 含めないもの：会話の本文・通知の本文、WebView の Cookie・ログインの状態、外部サービスのトークン、端末の鍵。
 */

/** エクスポートする範囲。 */
data class ExportOptions(
    /** null なら全員 */
    val characters: Set<String>?,
    val settings: Boolean = true,
    val schedules: Boolean = true,
    val connectors: Boolean = true,
    val looks: Boolean = true,
    /** 会話の URL・会話 ID（個人を特定しうる情報） */
    val chatIds: Boolean = false,
    /** API キー（暗号化が必須） */
    val apiKeys: Boolean = false,
    /** ブラウザのパスワード・連携の設定値（暗号化が必須） */
    val passwords: Boolean = false,
    /** null なら暗号化しない */
    val password: CharArray? = null,
)

/** 読み込んだバックアップの内容（復元前の確認用）。 */
class BackupPreview(
    val created: String,
    val appVersion: String,
    val encrypted: Boolean,
    val characters: List<CharacterEntry>,
    val hasSettings: Boolean,
    val hasSchedules: Boolean,
    val hasConnectors: Boolean,
    val hasLooks: Boolean,
    val hasChatIds: Boolean,
    val hasSecrets: Boolean,
    internal val staging: File,
) {
    class CharacterEntry(val id: String, val name: String, val exists: Boolean)
}

enum class Conflict(val label: String) { OVERWRITE("上書き"), RENAME("別のキャラクターとして追加"), SKIP("復元しない") }

/** 復元する範囲。 */
data class RestoreOptions(
    val characters: Map<String, Conflict>,
    val settings: Boolean,
    val schedules: Boolean,
    val connectors: Boolean,
    val looks: Boolean,
    val chatIds: Boolean,
    val secrets: Boolean,
)

class BackupManager(private val context: Context, private val c: AppContainer) {

    private val files get() = context.filesDir

    // ===================== エクスポート =====================

    suspend fun export(out: OutputStream, opt: ExportOptions) = withContext(Dispatchers.IO) {
        val secrets = opt.apiKeys || opt.passwords
        if (secrets && opt.password == null) throw IOException("パスワード・API キーを含めるときは暗号化が必要です")
        val inner = ByteArrayOutputStream()
        val included = JSONArray()
        ZipOutputStream(inner).use { z ->
            val chars = c.mascots.mascots.value.filter { opt.characters == null || it.id in opt.characters }
            for (m in chars) {
                val dir = m.dir
                dir.listFiles().orEmpty().filter { it.isFile && allowedExt(it.name) }.forEach { f ->
                    var bytes = f.readBytes()
                    // 会話の識別子（ChatGPT の会話 URL）は選んだときだけ
                    if (f.name == "meta.json" && !opt.chatIds) {
                        val meta = JSONObject(String(bytes, Charsets.UTF_8))
                        meta.optJSONObject("connection")?.put("chatUrl", "")
                        bytes = meta.toString(2).toByteArray()
                    }
                    z.put("characters/${m.id}/${f.name}", bytes)
                }
                included.put(JSONObject().put("id", m.id).put("name", m.name))
            }
            if (opt.settings) z.put("settings.json", c.settings.exportPrefs().toString(2).toByteArray())
            if (opt.schedules) File(files, "schedules.json").takeIf { it.isFile }?.let { z.put("schedules.json", it.readBytes()) }
            if (opt.connectors) {
                File(files, "connectors").listFiles { f -> f.extension == "json" }.orEmpty().forEach { z.put("connectors/specs/${it.name}", it.readBytes()) }
                File(files, "mcp_servers.json").takeIf { it.isFile }?.let { z.put("connectors/mcp_servers.json", it.readBytes()) }
                val enabled = JSONObject()
                c.connectors.all().forEach { enabled.put(it.id, c.connectors.store.isEnabled(it.id)) }
                z.put("connectors/state.json", enabled.toString().toByteArray())
            }
            if (opt.looks) {
                File(files, "vscode-themes").listFiles { f -> f.extension == "json" }.orEmpty().forEach { z.put("looks/vscode-themes/${it.name}", it.readBytes()) }
                File(files, "fonts").listFiles { f -> f.isFile && allowedExt(f.name) }.orEmpty().forEach { z.put("looks/fonts/${it.name}", it.readBytes()) }
            }
            if (opt.chatIds) {
                val refs = JSONObject()
                context.getSharedPreferences("conversation_refs", Context.MODE_PRIVATE).all.forEach { (k, v) ->
                    val id = k.substringBefore('/')
                    if (v is String && (opt.characters == null || id in opt.characters)) refs.put(k, v)
                }
                z.put("refs.json", refs.toString().toByteArray())
            }
            if (secrets) z.put("secrets.json", secretsJson(opt.apiKeys, opt.passwords).toString().toByteArray())
            val contents = JSONObject()
                .put("characters", included)
                .put("settings", opt.settings).put("schedules", opt.schedules).put("connectors", opt.connectors)
                .put("looks", opt.looks).put("chatIds", opt.chatIds).put("secrets", secrets)
            z.put("contents.json", contents.toString(2).toByteArray())
        }

        val manifest = JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("created", java.time.OffsetDateTime.now().toString())
            .put("app", appVersion())
            .put("encrypted", opt.password != null)
        ZipOutputStream(out).use { z ->
            val pw = opt.password
            if (pw == null) {
                z.put("manifest.json", manifest.toString(2).toByteArray())
                // 中身を展開して格納
                ZipInputStream(ByteArrayInputStream(inner.toByteArray())).use { zin ->
                    while (true) {
                        val e = zin.nextEntry ?: break
                        z.put(e.name, zin.readBytes())
                    }
                }
            } else {
                val salt = BackupCrypto.random(16)
                val nonce = BackupCrypto.random(12)
                manifest.put(
                    "kdf",
                    JSONObject().put("alg", "argon2id").put("m", BackupCrypto.MEMORY_KIB).put("t", BackupCrypto.ITERATIONS)
                        .put("p", BackupCrypto.PARALLELISM).put("salt", b64(salt)),
                ).put("cipher", JSONObject().put("alg", "AES-256-GCM").put("nonce", b64(nonce)))
                val header = manifest.toString(2).toByteArray()
                val key = BackupCrypto.deriveKey(pw, salt, BackupCrypto.MEMORY_KIB, BackupCrypto.ITERATIONS, BackupCrypto.PARALLELISM)
                val payload = try {
                    BackupCrypto.encrypt(key, nonce, header, inner.toByteArray())
                } finally {
                    key.fill(0)
                }
                z.put("manifest.json", header)
                z.put("payload.bin", payload)
            }
        }
    }

    /** アプリが管理している秘密情報（API キー・ブラウザのパスワード・連携の設定値）。 */
    private suspend fun secretsJson(apiKeys: Boolean, passwords: Boolean): JSONObject {
        val s = c.settings.current()
        val keys = JSONObject()
        if (apiKeys) Provider.entries.forEach { p -> s.keyFor(p).takeIf { it.isNotBlank() }?.let { keys.put(p.name, it) } }
        val charKeys = JSONObject()
        if (apiKeys) c.composition.allCharacterKeys().forEach { (id, m) ->
            charKeys.put(id, JSONObject().apply { m.forEach { (p, k) -> put(p.name, k) } })
        }
        val vault = JSONArray()
        if (passwords) c.vault.list.value.forEach { vault.put(JSONObject().put("host", it.host).put("user", it.username).put("pass", it.password)) }
        val conn = JSONObject()
        if (passwords) c.connectors.all().forEach { cn ->
            val o = JSONObject()
            cn.settings().forEach { f -> c.connectors.store.setting(cn.id, f.key).takeIf { it.isNotBlank() }?.let { o.put(f.key, it) } }
            if (o.length() > 0) conn.put(cn.id, o)
        }
        return JSONObject().put("apiKeys", keys).put("characterKeys", charKeys).put("vault", vault).put("connectors", conn)
    }

    // ===================== インポート =====================

    /** バックアップを読み、検証して一時領域に展開する（まだ何も書き換えない）。 */
    suspend fun inspect(input: InputStream, password: CharArray?): BackupPreview = withContext(Dispatchers.IO) {
        val outer = readZip(input)
        val headerBytes = outer["manifest.json"] ?: throw IOException("PocketSecretary のバックアップではありません")
        val manifest = runCatching { JSONObject(String(headerBytes, Charsets.UTF_8)) }.getOrNull() ?: throw IOException("目次が読めません")
        if (manifest.optString("format") != FORMAT) throw IOException("PocketSecretary のバックアップではありません")
        if (manifest.optInt("version") > VERSION) throw IOException("新しい形式のバックアップです。アプリを更新してください")
        val encrypted = manifest.optBoolean("encrypted")
        val entries: Map<String, ByteArray> = if (encrypted) {
            val pw = password ?: throw NeedPassword()
            val kdf = manifest.optJSONObject("kdf") ?: throw IOException("暗号化の情報がありません")
            if (kdf.optString("alg") != "argon2id") throw IOException("対応していない暗号化方式です")
            val cipher = manifest.optJSONObject("cipher") ?: throw IOException("暗号化の情報がありません")
            val key = BackupCrypto.deriveKey(pw, unb64(kdf.optString("salt")), kdf.optInt("m"), kdf.optInt("t"), kdf.optInt("p"))
            val plain = try {
                BackupCrypto.decrypt(key, unb64(cipher.optString("nonce")), headerBytes, outer["payload.bin"] ?: throw IOException("中身がありません"))
            } finally {
                key.fill(0)
            }
            readZip(ByteArrayInputStream(plain))
        } else outer - "manifest.json"

        val contents = entries["contents.json"]?.let { JSONObject(String(it, Charsets.UTF_8)) } ?: throw IOException("目次（contents.json）がありません")
        // 一時領域に展開（パスは検証済み）
        val staging = File(context.cacheDir, "restore-${System.currentTimeMillis()}").apply { deleteRecursively(); mkdirs() }
        for ((name, bytes) in entries) {
            val f = File(staging, name)
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
        }
        val existing = c.mascots.mascots.value.map { it.id }.toSet()
        val chars = contents.optJSONArray("characters") ?: JSONArray()
        val list = (0 until chars.length()).mapNotNull { i ->
            val o = chars.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            if (!ID.matches(id) || !File(staging, "characters/$id/meta.json").isFile) return@mapNotNull null
            BackupPreview.CharacterEntry(id, o.optString("name").take(60), id in existing)
        }
        BackupPreview(
            created = manifest.optString("created"),
            appVersion = manifest.optString("app"),
            encrypted = encrypted,
            characters = list,
            hasSettings = contents.optBoolean("settings") && entries.containsKey("settings.json"),
            hasSchedules = contents.optBoolean("schedules") && entries.containsKey("schedules.json"),
            hasConnectors = contents.optBoolean("connectors"),
            hasLooks = contents.optBoolean("looks"),
            hasChatIds = contents.optBoolean("chatIds") && entries.containsKey("refs.json"),
            hasSecrets = contents.optBoolean("secrets") && entries.containsKey("secrets.json"),
            staging = staging,
        )
    }

    class NeedPassword : Exception("パスワードを入力してください")

    fun discard(p: BackupPreview) {
        p.staging.deleteRecursively()
    }

    /**
     * 復元する。差し替えるファイルは先に退避し、途中で失敗したらすべて元に戻す。
     * 復元のあとはアプリを再起動して読み込み直す。
     */
    suspend fun restore(p: BackupPreview, opt: RestoreOptions) = withContext(Dispatchers.IO) {
        val st = p.staging
        val tx = Transaction(File(context.cacheDir, "restore-undo-${System.currentTimeMillis()}"))
        try {
            // ---- キャラクター ----
            val mascotsDir = File(files, "mascots").apply { mkdirs() }
            val idMap = HashMap<String, String>()
            for (ch in p.characters) {
                val policy = opt.characters[ch.id] ?: Conflict.SKIP
                if (policy == Conflict.SKIP) continue
                val newId = if (policy == Conflict.RENAME && ch.exists) UUID.randomUUID().toString().take(12) else ch.id
                idMap[ch.id] = newId
                tx.replaceDir(File(st, "characters/${ch.id}"), File(mascotsDir, newId))
                // 新しい画像として扱われるよう更新日時をそろえ、骨格の対応を保つ
                File(mascotsDir, newId).listFiles().orEmpty().filter { it.name.endsWith(".skel.json") }.forEach { skel ->
                    val img = File(skel.parentFile, skel.name.removeSuffix(".skel.json") + ".png")
                    runCatching {
                        val o = JSONObject(skel.readText())
                        o.put("src", img.lastModified())
                        skel.writeText(o.toString())
                    }
                }
            }
            // ---- 定期実行 ----
            if (opt.schedules && p.hasSchedules) tx.replaceFile(File(st, "schedules.json"), File(files, "schedules.json"))
            // ---- 外部連携の構成 ----
            if (opt.connectors && p.hasConnectors) {
                File(st, "connectors/specs").listFiles().orEmpty().forEach { tx.replaceFile(it, File(files, "connectors/${it.name}")) }
                File(st, "connectors/mcp_servers.json").takeIf { it.isFile }?.let { tx.replaceFile(it, File(files, "mcp_servers.json")) }
            }
            // ---- テーマ・フォント ----
            if (opt.looks && p.hasLooks) {
                File(st, "looks/vscode-themes").listFiles().orEmpty().forEach { tx.replaceFile(it, File(files, "vscode-themes/${it.name}")) }
                File(st, "looks/fonts").listFiles().orEmpty().forEach { tx.replaceFile(it, File(files, "fonts/${it.name}")) }
            }

            // ここまででファイルの差し替えは完了。以降は設定の書き込み（失敗したらファイルも戻す）
            val secrets = if (opt.secrets && p.hasSecrets) JSONObject(File(st, "secrets.json").readText()) else null
            if (opt.settings && p.hasSettings) {
                val keys = secrets?.optJSONObject("apiKeys")?.let { o -> Provider.entries.associateWith { o.optString(it.name) }.filterValues { it.isNotBlank() } }
                val prefs = JSONObject(File(st, "settings.json").readText())
                val active = prefs.optJSONObject("active_mascot")?.optString("v")?.let { idMap[it] ?: it }
                c.settings.importPrefs(prefs, keys, active)
            } else if (secrets != null) {
                val keys = secrets.optJSONObject("apiKeys")?.let { o -> Provider.entries.associateWith { o.optString(it.name) }.filterValues { it.isNotBlank() } }
                c.settings.importPrefs(JSONObject(), keys, null)
            }
            if (opt.connectors && p.hasConnectors) {
                File(st, "connectors/state.json").takeIf { it.isFile }?.let { f ->
                    val o = JSONObject(f.readText())
                    o.keys().forEach { id -> c.connectors.store.setEnabled(id, o.optBoolean(id, true)) }
                }
            }
            if (secrets != null) {
                secrets.optJSONObject("characterKeys")?.let { o ->
                    o.keys().forEach { id ->
                        val mapped = idMap[id] ?: return@forEach
                        o.optJSONObject(id)?.let { kv -> Provider.entries.forEach { p -> kv.optString(p.name).takeIf { it.isNotBlank() }?.let { c.composition.setCharacterKey(mapped, p, it) } } }
                    }
                }
                secrets.optJSONArray("vault")?.let { a ->
                    for (i in 0 until minOf(a.length(), 500)) a.optJSONObject(i)?.let { o ->
                        c.vault.put(Credential(o.optString("host"), o.optString("user"), o.optString("pass")))
                    }
                }
                secrets.optJSONObject("connectors")?.let { o ->
                    o.keys().forEach { id -> o.optJSONObject(id)?.let { kv -> kv.keys().forEach { k -> c.connectors.store.setSetting(id, k, kv.optString(k)) } } }
                }
            }
            if (opt.chatIds && p.hasChatIds) {
                val refs = JSONObject(File(st, "refs.json").readText())
                val e = context.getSharedPreferences("conversation_refs", Context.MODE_PRIVATE).edit()
                refs.keys().forEach { k ->
                    val id = k.substringBefore('/')
                    val mapped = idMap[id] ?: return@forEach
                    e.putString(mapped + "/" + k.substringAfter('/'), refs.optString(k))
                }
                e.commit()
            }
            tx.commit()
        } catch (e: Exception) {
            tx.rollback()
            throw IOException("復元に失敗したため、元の状態に戻しました: ${e.message}", e)
        } finally {
            discard(p)
        }
    }

    /** 差し替えたファイル・フォルダーを退避し、失敗時に戻す。 */
    private class Transaction(private val undoDir: File) {
        private val moved = ArrayList<Pair<File, File?>>() // 復元先 → 退避先（新規なら null）

        fun replaceDir(src: File, dst: File) {
            val bak = if (dst.exists()) File(undoDir, "d${moved.size}").also { undoDir.mkdirs(); if (!dst.renameTo(it)) throw IOException("退避できません") } else null
            moved += dst to bak
            if (!src.copyRecursively(dst, overwrite = true)) throw IOException("コピーできません")
        }

        fun replaceFile(src: File, dst: File) {
            if (!src.isFile) return
            dst.parentFile?.mkdirs()
            val bak = if (dst.exists()) File(undoDir, "f${moved.size}").also { undoDir.mkdirs(); if (!dst.renameTo(it)) throw IOException("退避できません") } else null
            moved += dst to bak
            src.copyTo(dst, overwrite = true)
        }

        fun rollback() {
            for ((dst, bak) in moved.asReversed()) {
                runCatching {
                    dst.deleteRecursively()
                    bak?.renameTo(dst)
                }
            }
            undoDir.deleteRecursively()
        }

        fun commit() {
            undoDir.deleteRecursively()
        }
    }

    // ===================== 共通 =====================

    /** ZIP を読み、名前・件数・大きさを検証する（パスの書き換え・展開爆弾・実行ファイルを拒否）。 */
    private fun readZip(input: InputStream): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(input).use { z ->
            while (true) {
                val e: ZipEntry = z.nextEntry ?: break
                if (e.isDirectory) continue
                val name = e.name
                if (!safeName(name)) throw IOException("不正なファイル名が含まれています: ${name.take(80)}")
                if (out.size >= MAX_ENTRIES) throw IOException("ファイルの数が多すぎます")
                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(64 * 1024)
                while (true) {
                    val n = z.read(chunk)
                    if (n < 0) break
                    buf.write(chunk, 0, n)
                    total += n
                    if (buf.size() > MAX_FILE || total > MAX_TOTAL) throw IOException("バックアップが大きすぎます")
                }
                if (out.put(name, buf.toByteArray()) != null) throw IOException("同じ名前のファイルが重複しています")
            }
        }
        return out
    }

    private fun safeName(n: String): Boolean {
        if (n.isEmpty() || n.length > 200 || n.startsWith("/") || n.contains('\\') || n.contains("..") || n.contains(':')) return false
        val parts = n.split('/')
        if (parts.any { it.isEmpty() }) return false
        return when (parts[0]) {
            "manifest.json", "payload.bin", "contents.json", "settings.json", "secrets.json", "schedules.json", "refs.json" -> parts.size == 1
            "characters" -> parts.size == 3 && ID.matches(parts[1]) && allowedExt(parts[2])
            "connectors" -> (parts.size == 2 && parts[1] in setOf("mcp_servers.json", "state.json")) ||
                (parts.size == 3 && parts[1] == "specs" && parts[2].endsWith(".json"))
            "looks" -> parts.size == 3 && parts[1] in setOf("vscode-themes", "fonts") && allowedExt(parts[2])
            else -> false
        }
    }

    private fun allowedExt(name: String) = name.substringAfterLast('.', "").lowercase() in setOf("json", "png", "webp", "jpg", "jpeg", "anim", "ttf", "otf", "ttc", "txt")

    private fun ZipOutputStream.put(name: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(name))
        write(bytes)
        closeEntry()
    }

    private fun appVersion() = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = runCatching { Base64.decode(s, Base64.NO_WRAP) }.getOrNull() ?: throw IOException("暗号化の情報が不正です")

    companion object {
        const val FORMAT = "pocketsecretary-backup"
        const val VERSION = 1
        private val ID = Regex("[A-Za-z0-9_-]{1,64}")
        private const val MAX_ENTRIES = 3000
        private const val MAX_FILE = 64L * 1024 * 1024
        private const val MAX_TOTAL = 400L * 1024 * 1024
    }
}
