package com.replyassist

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.replyassist.data.DailyTokenUsage
import com.replyassist.data.TokenUsageSummary
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.CancellationException

@Composable
internal fun TokenUsageDialog(model: ReplyViewModel, close: () -> Unit) {
    var month by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<TokenUsageSummary>?>(null) }
    var daily by remember { mutableStateOf(emptyList<DailyTokenUsage>()) }
    var error by remember { mutableStateOf(false) }
    val today = remember { LocalDate.now() }
    LaunchedEffect(month) {
        rows = null
        daily = emptyList()
        error = false
        try {
            if (month) {
                val (monthlyRows, dailyRows) = model.monthlyTokenUsage(today)
                daily = dailyRows
                rows = monthlyRows
            } else {
                rows = model.tokenUsage(today, today)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Token 用量") },
        text = {
            val entries = rows
            LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !month, onClick = { month = false }, label = { Text("今天") })
                        FilterChip(selected = month, onClick = { month = true }, label = { Text("本月") })
                    }
                }
                item {
                    when {
                        error -> Text("无法读取用量，请重新打开查询。")
                        entries == null -> Text("正在读取…")
                        entries.isEmpty() -> Text("这段时间暂无用量记录。")
                        else -> {
                            val input = entries.sumOf { it.inputTokens }
                            val output = entries.sumOf { it.outputTokens }
                            Text("合计 ${millionTokens(input + output)}", style = MaterialTheme.typography.titleMedium)
                            Text("${entries.sumOf { it.requests }} 次调用", style = MaterialTheme.typography.bodySmall)
                            TokenTotalsChart(input, output)
                        }
                    }
                }
                if (month && entries != null && !error) {
                    item { DailyTokenChart(today, daily) }
                }
                if (entries != null) items(entries) { row ->
                    Column {
                        Text("${row.purpose} · ${row.provider}", style = MaterialTheme.typography.titleSmall)
                        Text(row.model)
                        Text("输入 ${millionTokens(row.inputTokens)} · 输出 ${millionTokens(row.outputTokens)} · ${row.requests} 次")
                    }
                }
                item { Text("统计本 App 收到的 Token 用量。", style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("关闭") } },
    )
}

private fun millionTokens(tokens: Long): String =
    BigDecimal.valueOf(tokens, 6).stripTrailingZeros().toPlainString() + "百万"

@Composable
private fun TokenTotalsChart(input: Long, output: Long) {
    val maxTokens = maxOf(input, output, 1)
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(Triple("输入", input, colors.primary), Triple("输出", output, colors.tertiary))
            .forEach { (label, value, color) ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.height(64.dp), contentAlignment = Alignment.BottomCenter) {
                        UsageBar(value, maxTokens, 64, color, width = 40)
                    }
                    Text("$label ${millionTokens(value)}", style = MaterialTheme.typography.labelSmall)
                }
            }
    }
}

@Composable
private fun DailyTokenChart(today: LocalDate, recorded: List<DailyTokenUsage>) {
    val days = remember(today, recorded) {
        val byDate = recorded.associateBy(DailyTokenUsage::day)
        (1..today.dayOfMonth).map { day ->
            val date = today.withDayOfMonth(day).toString()
            byDate[date] ?: DailyTokenUsage(date, 0, 0)
        }
    }
    val maxTokens = days.maxOf { it.inputTokens + it.outputTokens }
    var selectedIndex by remember(today) { mutableStateOf(days.lastIndex) }
    val selected = days[selectedIndex]
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState(initial = Int.MAX_VALUE)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("每日用量", style = MaterialTheme.typography.titleSmall)
        Text("纵轴上限 ${millionTokens(maxTokens)} · 横轴为日期", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("■ 输入", color = colors.primary, style = MaterialTheme.typography.labelSmall)
            Text("■ 输出", color = colors.tertiary, style = MaterialTheme.typography.labelSmall)
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(scroll).selectableGroup()) {
            days.forEachIndexed { index, row ->
                Column(
                    Modifier.width(44.dp).selectable(
                        index == selectedIndex, role = Role.Tab, onClick = { selectedIndex = index },
                    ).semantics {
                        contentDescription = "${index + 1}日，输入 ${millionTokens(row.inputTokens)}，输出 ${millionTokens(row.outputTokens)}"
                    }.padding(top = 4.dp, bottom = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.height(88.dp), contentAlignment = Alignment.BottomCenter) {
                        Column {
                            UsageBar(row.outputTokens, maxTokens.coerceAtLeast(1), 88, colors.tertiary, width = 18)
                            UsageBar(row.inputTokens, maxTokens.coerceAtLeast(1), 88, colors.primary, width = 18)
                        }
                    }
                    Box(Modifier.width(44.dp).height(1.dp).background(colors.outlineVariant))
                    Text("${index + 1}", style = MaterialTheme.typography.labelSmall,
                        color = if (index == selectedIndex) colors.primary else colors.onSurfaceVariant)
                }
            }
        }
        Text(
            "${today.monthValue}月${selectedIndex + 1}日 · 合计 ${millionTokens(selected.inputTokens + selected.outputTokens)}",
            style = MaterialTheme.typography.labelMedium,
        )
        Text("输入 ${millionTokens(selected.inputTokens)} · 输出 ${millionTokens(selected.outputTokens)}",
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun UsageBar(value: Long, max: Long, chartHeight: Int, color: Color, width: Int) {
    val height = (chartHeight * (value.toDouble() / max)).toFloat()
    Box(Modifier.width(width.dp).height(height.dp).background(color))
}
