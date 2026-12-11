package io.github.sylphs74.pocketsecretary.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.sylphs74.pocketsecretary.store.CharacterStore
import io.github.sylphs74.pocketsecretary.store.StoreItem
import io.github.sylphs74.pocketsecretary.ui.components.BackTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** キャラクターストア：自由に使える画像（CC0・パブリックドメイン）を検索し、そこからポケットセクレタリーを作る。 */
@Composable
fun CharacterStoreScreen(vm: SettingsViewModel, onCreated: (String) -> Unit, onBack: () -> Unit) {
    val results by vm.storeResults.collectAsStateWithLifecycle()
    val loading by vm.storeLoading.collectAsStateWithLifecycle()
    val importing by vm.storeImporting.collectAsStateWithLifecycle()
    val hasMore by vm.storeHasMore.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(msg) { msg?.let { snackbar.showSnackbar(it); vm.message.value = null } }
    var query by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf<StoreItem?>(null) }
    LaunchedEffect(Unit) { if (results.isEmpty()) vm.searchStore("") }

    picked?.let { item ->
        AlertDialog(
            onDismissRequest = { picked = null },
            title = { Text("この画像から作りますか？") },
            text = {
                Column {
                    NetImage(vm, item, Modifier.fillMaxWidth().aspectRatio(1f), ContentScale.Fit)
                    Text(item.credit, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                    Text(
                        "取り込んだあと、AI で全身とポーズを作るか、画像をそのまま使うかを選べます。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { picked = null; vm.importFromStore(item, onCreated) }) { Text("取り込む") }
            },
            dismissButton = { TextButton(onClick = { picked = null }) { Text("やめる") } },
        )
    }

    Scaffold(topBar = { BackTopBar("キャラクターストア", onBack) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(150.dp),
            modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("検索（英語が見つかりやすい。例: anime girl, robot, cat）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { vm.searchStore(query) }),
                        trailingIcon = { IconButton(onClick = { vm.searchStore(query) }) { Icon(Icons.Filled.Search, contentDescription = "検索") } },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Openverse で、自由に使える画像（CC0・パブリックドメイン）だけを探します。" +
                            (if (query.isBlank()) "（いまは「${CharacterStore.DEFAULT_QUERY}」の結果）" else ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                    if (loading || importing != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            items(results, key = { it.id }) { item ->
                Card(Modifier.fillMaxWidth().clickable(enabled = importing == null) { picked = item }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)) {
                        NetImage(vm, item, Modifier.fillMaxSize(), ContentScale.Crop)
                        if (importing == item.id) CircularProgressIndicator(Modifier.align(Alignment.Center))
                    }
                    Text(
                        item.title.ifBlank { "無題" },
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    Text(
                        listOf(item.creator, item.licenseLabel).filter { it.isNotBlank() }.joinToString(" ・ "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                    )
                }
            }
            if (hasMore && results.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TextButton(onClick = { vm.searchStore(query, more = true) }, enabled = !loading) { Text("もっと見る") }
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    "画像は各サイト（Wikimedia Commons など）から直接取り込みます。CC0・パブリックドメインの画像は出典の表示が不要ですが、どこから来た画像かはポケットセクレタリーの画面に残します。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
    }
}

private val thumbCache = LruCache<String, ImageBitmap>(80)

/** ネットの画像（一覧のサムネイル）。サムネイルを作れないサイトの画像は、元の画像を縮めて出す。どちらも読めなければその旨を出す。 */
@Composable
private fun NetImage(vm: SettingsViewModel, item: StoreItem, modifier: Modifier, scale: ContentScale) {
    val key = item.id
    var failed by remember(key) { mutableStateOf(false) }
    val bmp by produceState(thumbCache.get(key), key) {
        if (value != null) return@produceState
        for (url in listOf(item.thumbnail, item.url).distinct()) {
            val b = runCatching {
                val bytes = vm.c.store.thumbnail(url)
                withContext(Dispatchers.Default) {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                    var sample = 1
                    while (o.outWidth / (sample * 2) >= 400 && o.outHeight / (sample * 2) >= 400) sample *= 2
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
                }
            }.getOrNull()
            if (b != null) {
                thumbCache.put(key, b)
                value = b
                return@produceState
            }
        }
        failed = true
    }
    when {
        bmp != null -> Image(bmp!!, contentDescription = null, modifier = modifier, contentScale = scale)
        failed -> Box(modifier, contentAlignment = Alignment.Center) {
            Text("画像を読めませんでした", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        else -> Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) }
    }
}
