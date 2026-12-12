package io.github.sylphs74.pocketsecretary.ui

import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.sylphs74.pocketsecretary.llm.UsageMeter
import io.github.sylphs74.pocketsecretary.ui.components.BackTopBar
import io.github.sylphs74.pocketsecretary.ui.components.SectionHeader

/** AI の使用量（トークン）：機能ごと・モデルごとに、今日・7 日・30 日の合計を出す（非公開版だけ）。 */
@Composable
fun UsageScreen(onBack: () -> Unit) {
    var days by remember { mutableIntStateOf(1) }
    var tick by remember { mutableIntStateOf(0) }
    val rows = remember(days, tick) { UsageMeter.rows(days) }
    // グラフ：今日は 1 時間ごと、7 日は 6 時間ごと、30 日は 1 日ごと
    val daily = remember(days, tick) { UsageMeter.series(days) }
    var confirm by remember { mutableStateOf(false) }
    Scaffold(topBar = { BackTopBar("AI の使用量", onBack) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1 to "今日", 7 to "7 日", 30 to "30 日").forEach { (d, label) ->
                        FilterChip(selected = days == d, onClick = { days = d }, label = { Text(label) })
                    }
                }
                val input = rows.sumOf { it.input }
                val cached = rows.sumOf { it.cached }
                val output = rows.sumOf { it.output }
                Text(
                    "合計 ${rows.sumOf { it.calls }} 回 ・ 入力 ${fmt(input)}（うちキャッシュ ${pct(cached, input)}）・ 出力 ${fmt(output)}",
                    Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
                // 機能ごとの色（多い順。グラフと下の割合で同じ色にする）
                val order = rows.groupBy { it.category }.mapValues { (_, l) -> l.sumOf { it.input + it.output } }
                    .entries.sortedByDescending { it.value }.map { it.key }
                    .let { o -> o + daily.flatMap { it.second.keys }.distinct().filter { it !in o } }
                val palette = categoryColors(MaterialTheme.colorScheme.primary, order.size)
                val colors = order.mapIndexed { i, c -> c to palette[i] }.toMap()
                UsageChart(daily, days, order, colors)
                CategoryBars(rows, colors)
                Text(
                    "トークンの数です（料金はモデルごとの単価で決まります）。キャッシュされた入力は、ふつうの入力より大幅に安く数えられます。画像の作成はトークンあたりの単価が高く、読み上げは回数だけを数えます。",
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (rows.isEmpty()) {
                item { Text("まだ記録がありません", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall) }
            }
            rows.groupBy { it.category }.forEach { (category, list) ->
                item { SectionHeader(category) }
                items(list) { r ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                        Text(r.model, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${r.calls} 回 ・ 入力 ${fmt(r.input)}（キャッシュ ${pct(r.cached, r.input)}）・ 出力 ${fmt(r.output)} ・ 1 回あたり入力 ${fmt(r.input / r.calls.coerceAtLeast(1))}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item {
                TextButton(onClick = { confirm = true }, modifier = Modifier.padding(8.dp)) { Text("記録を消す") }
                if (confirm) {
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { confirm = false },
                        title = { Text("使用量の記録を消しますか？") },
                        text = { Text("端末に残している使用量の記録をすべて消します（AI の会話や設定は消えません）。") },
                        confirmButton = { TextButton(onClick = { UsageMeter.clear(); confirm = false; tick++ }) { Text("消す") } },
                        dismissButton = { TextButton(onClick = { confirm = false }) { Text("キャンセル") } },
                    )
                }
            }
        }
    }
}

private fun fmt(n: Long): String = when {
    n >= 1_000_000 -> "%.2fM".format(n / 1_000_000.0)
    n >= 1_000 -> "%.1fk".format(n / 1_000.0)
    else -> n.toString()
}

private fun pct(part: Long, whole: Long): String = if (whole <= 0) "-" else "${part * 100 / whole}%"

/**
 * 機能ごとの色を、テーマの色から作る。1 色目はテーマの主色そのもの、2 色目以降は色相を黄金角（約 137.5°）ずつずらし、
 * 彩度・明るさは主色に近いまま（見分けやすいよう少しだけ広げる）にする。
 */
private fun categoryColors(primary: androidx.compose.ui.graphics.Color, n: Int): List<androidx.compose.ui.graphics.Color> {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(primary.toArgb(), hsv)
    val sat = hsv[1].coerceIn(0.45f, 0.85f)
    val v = hsv[2].coerceIn(0.6f, 0.95f)
    return (0 until n).map { i ->
        if (i == 0) primary
        else androidx.compose.ui.graphics.Color(
            android.graphics.Color.HSVToColor(floatArrayOf((hsv[0] + i * 137.5f) % 360f, sat, if (i % 2 == 0) v else (v * 0.85f).coerceAtLeast(0.55f))),
        )
    }
}

/** 使用量の推移（積み上げ棒：機能ごとの入力＋出力のトークン）。 */
@Composable
private fun UsageChart(
    daily: List<Pair<java.time.LocalDateTime, Map<String, LongArray>>>,
    days: Int,
    order: List<String>,
    colors: Map<String, androidx.compose.ui.graphics.Color>,
) {
    val cs = MaterialTheme.colorScheme
    val max = daily.maxOfOrNull { (_, m) -> m.values.sumOf { it[1] + it[3] } }?.coerceAtLeast(1) ?: 1
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            when { days <= 1 -> "1 時間ごと"; days <= 7 -> "6 時間ごと"; else -> "1 日ごと" } + "（入力＋出力、最大 ${fmt(max)}）",
            style = MaterialTheme.typography.labelMedium,
        )
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(140.dp).padding(top = 6.dp)) {
            val n = daily.size.coerceAtLeast(1)
            val slot = size.width / n
            val bar = slot * 0.7f
            // 目盛り線（半分・上端）
            listOf(0.5f, 1f).forEach { f ->
                val y = size.height * (1 - f)
                drawLine(cs.outlineVariant, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), strokeWidth = 1f)
            }
            daily.forEachIndexed { i, (_, m) ->
                val x = i * slot + (slot - bar) / 2
                var bottom = size.height
                // 多い機能から下に積む
                order.forEach { c ->
                    val v = m[c] ?: return@forEach
                    val value = v[1] + v[3]
                    if (value <= 0) return@forEach
                    val h = size.height * value / max.toFloat()
                    drawRect(colors[c] ?: cs.primary, androidx.compose.ui.geometry.Offset(x, bottom - h), androidx.compose.ui.geometry.Size(bar, h))
                    bottom -= h
                }
            }
        }
        // 時刻・日付（両端と真ん中）
        Row(Modifier.fillMaxWidth()) {
            val f = java.time.format.DateTimeFormatter.ofPattern(if (days <= 1) "H:00" else if (days <= 7) "M/d H時" else "M/d")
            Text(daily.firstOrNull()?.first?.format(f).orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
            Text(daily.getOrNull(daily.size / 2)?.first?.format(f).orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Text(daily.lastOrNull()?.first?.format(f).orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.End)
        }
    }
}

/** 機能ごとの割合（入力＋出力のトークン）。 */
@Composable
private fun CategoryBars(rows: List<UsageMeter.Row>, colors: Map<String, androidx.compose.ui.graphics.Color>) {
    val by = rows.groupBy { it.category }.mapValues { (_, l) -> l.sumOf { it.input + it.output } }.entries.sortedByDescending { it.value }
    val total = by.sumOf { it.value }.coerceAtLeast(1)
    if (by.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("機能ごと（色はグラフと同じ）", style = MaterialTheme.typography.labelMedium)
        val track = MaterialTheme.colorScheme.surfaceVariant
        by.forEach { (category, value) ->
            val color = colors[category] ?: MaterialTheme.colorScheme.secondary
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.foundation.Canvas(Modifier.size(10.dp)) { drawRect(color) }
                Text(" $category", Modifier.width(96.dp), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                androidx.compose.foundation.Canvas(Modifier.weight(1f).height(12.dp)) {
                    drawRect(track)
                    drawRect(color, size = androidx.compose.ui.geometry.Size(size.width * value / total.toFloat(), size.height))
                }
                Text(" ${value * 100 / total}%", Modifier.width(44.dp), style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
    }
}
