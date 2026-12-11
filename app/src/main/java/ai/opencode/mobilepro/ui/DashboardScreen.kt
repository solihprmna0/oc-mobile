package ai.opencode.mobilepro.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.opencode.mobilepro.R
import ai.opencode.mobilepro.data.model.UsageStats
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

@Composable
fun DashboardScreen(vm: OpenCodeViewModel) {
    val usage by vm.usage.collectAsState()
    val isLoading by vm.isLoading.collectAsState()
    var rangeDays by remember { mutableStateOf(7) }

    LaunchedEffect(Unit) { vm.loadUsage() }

    val filtered = remember(usage, rangeDays) {
        usage?.let { filterUsageByRange(it, rangeDays) } ?: null
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenHeader(
            title = stringResource(R.string.usage_title),
            subtitle = stringResource(R.string.usage_refresh)
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(1 to R.string.range_1h, 7 to R.string.range_7h, 30 to R.string.range_30h)
                    .forEach { (days, res) ->
                        AssistChip(
                            onClick = { rangeDays = days },
                            label = {
                                Text(
                                    stringResource(res),
                                    fontWeight = if (rangeDays == days) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        )
                    }
            }
            IconButton(onClick = { vm.loadUsage() }) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.usage_refresh))
            }
        }

        if (isLoading && usage == null) {
            Box(modifier = Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (filtered == null || (filtered.totalInputTokens == 0L && filtered.totalOutputTokens == 0L && filtered.totalCost == 0.0)) {
            Box(modifier = Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.usage_empty), style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    AssistChip(
                        onClick = { vm.loadUsage() },
                        label = { Text(stringResource(R.string.usage_refresh)) }
                    )
                }
            }
        } else {
            val stats = filtered
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "summary") {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(stringResource(R.string.usage_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                StatBlock(stringResource(R.string.usage_input), formatTokens(stats.totalInputTokens))
                                StatBlock(stringResource(R.string.usage_output), formatTokens(stats.totalOutputTokens))
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                StatBlock(stringResource(R.string.usage_total_cost), "$" + String.format("%.4f", stats.totalCost))
                                StatBlock(stringResource(R.string.usage_sessions), (stats.perDayInput.size + stats.perDayOutput.size).toString())
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            UsageBar(
                                label = stringResource(R.string.usage_input),
                                value = stats.totalInputTokens.toFloat(),
                                max = maxOf(stats.totalInputTokens, stats.totalOutputTokens, 1L).toFloat(),
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            UsageBar(
                                label = stringResource(R.string.usage_output),
                                value = stats.totalOutputTokens.toFloat(),
                                max = maxOf(stats.totalInputTokens, stats.totalOutputTokens, 1L).toFloat(),
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }

                item(key = "perday") {
                    Text(stringResource(R.string.usage_per_day), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                val days = (stats.perDayInput.keys + stats.perDayOutput.keys).toSortedSet()
                if (days.isEmpty()) {
                    item(key = "perday-empty") { Text(stringResource(R.string.usage_empty)) }
                } else {
                    val maxDay = days.maxOfOrNull { d ->
                        maxOf(stats.perDayInput[d] ?: 0L, stats.perDayOutput[d] ?: 0L)
                    } ?: 1L
                    items(days.toList().reversed(), key = { "day:$it" }) { day ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(day, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                Spacer(modifier = Modifier.height(4.dp))
                                UsageBar(
                                    label = stringResource(R.string.usage_input),
                                    value = (stats.perDayInput[day] ?: 0L).toFloat(),
                                    max = maxDay.toFloat(),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                UsageBar(
                                    label = stringResource(R.string.usage_output),
                                    value = (stats.perDayOutput[day] ?: 0L).toFloat(),
                                    max = maxDay.toFloat(),
                                    color = MaterialTheme.colorScheme.secondary
                                )
                                Text(
                                    "${stats.perDayInput[day] ?: 0L} / ${stats.perDayOutput[day] ?: 0L}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                item(key = "permodel") {
                    Text(stringResource(R.string.usage_per_model), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                val perModel = stats.perModel.entries.sortedByDescending { it.value }
                if (perModel.isEmpty()) {
                    item(key = "permodel-empty") { Text(stringResource(R.string.usage_empty)) }
                } else {
                    val maxModel = perModel.maxOf { it.value }.coerceAtLeast(1L)
                    items(perModel, key = { "model:${it.key}" }) { (model, tokens) ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(model, style = MaterialTheme.typography.bodyMedium, maxLines = 1, modifier = Modifier.weight(1f))
                                    Text(formatTokens(tokens), style = MaterialTheme.typography.labelMedium)
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                UsageBar(label = "", value = tokens.toFloat(), max = maxModel.toFloat(), color = MaterialTheme.colorScheme.tertiary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatBlock(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun UsageBar(label: String, value: Float, max: Float, color: Color) {
    val fraction = if (max <= 0f) 0f else (value / max).coerceIn(0f, 1f)
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        if (label.isNotBlank()) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(formatTokens(value.toLong()), style = MaterialTheme.typography.labelSmall)
            }
        }
        Box(
            modifier = Modifier.fillMaxWidth().height(10.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, androidx.compose.foundation.shape.RoundedCornerShape(5.dp))
        ) {
            Box(
                modifier = Modifier.fillMaxWidth(fraction.coerceAtLeast(0.02f)).height(10.dp)
                    .background(color, androidx.compose.foundation.shape.RoundedCornerShape(5.dp))
            )
        }
    }
}

private fun formatTokens(n: Long): String = when {
    n < 1000 -> n.toString()
    n < 1_000_000 -> String.format("%.1fk", n / 1000.0)
    else -> String.format("%.2fM", n / 1_000_000.0)
}

/** Keep only day buckets within the last [days] days (1/7/30 labelled 1H/7H/30H in strings). */
private fun filterUsageByRange(stats: UsageStats, days: Int): UsageStats {
    val cutoff = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -(days - 1)) }
    val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    fun keep(key: String): Boolean {
        val parsed = runCatching { fmt.parse(key) }.getOrNull() ?: return true
        return !parsed.before(cutoff.time)
    }
    val inMap = stats.perDayInput.filterKeys { keep(it) }
    val outMap = stats.perDayOutput.filterKeys { keep(it) }
    if (inMap.size == stats.perDayInput.size && outMap.size == stats.perDayOutput.size) return stats
    return stats.copy(
        totalInputTokens = inMap.values.sum(),
        totalOutputTokens = outMap.values.sum(),
        perDayInput = inMap,
        perDayOutput = outMap
    )
}
