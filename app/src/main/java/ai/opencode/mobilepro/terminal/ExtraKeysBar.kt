package ai.opencode.mobilepro.terminal

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * Row of extra terminal keys (`ESC`, `TAB`, `CTRL`, `ALT`, `-`, `/`, `|`, `~`, …)
 * shown under the terminal view.
 *
 * Behaviour (CONTRACT):
 *  - The row scrolls horizontally when the chips overflow.
 *  - `CTRL` and `ALT` are *toggle* chips: tapping one calls [onToggleCtrl] /
 *    [onToggleAlt] and the chip renders in the active (selected) state while
 *    the corresponding flag is set. They are not sent as keystrokes themselves;
 *    the caller applies them to the next real key.
 *  - Every other key is reported through [onKey] with the label exactly as
 *    configured (matching is case-insensitive on the caller side).
 *
 * The caller owns the Ctrl/Alt state (`ctrlActive`/`altActive`) and the
 * one-shot clearing after a key is consumed.
 *
 * @param keys chip labels, in order (typically from `AppSettings.extraKeys`,
 *             comma-separated in the settings store).
 * @param ctrlActive whether the Ctrl modifier is currently latched.
 * @param altActive whether the Alt modifier is currently latched.
 * @param onKey called with the label of a non-toggle chip when tapped.
 * @param onToggleCtrl called when the `CTRL` chip is tapped.
 * @param onToggleAlt called when the `ALT` chip is tapped.
 * @param modifier layout modifier for the row.
 */
@Composable
fun ExtraKeysBar(
    keys: List<String>,
    ctrlActive: Boolean,
    altActive: Boolean,
    onKey: (String) -> Unit,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollState = rememberScrollState()
    Row(
        modifier = modifier
            .horizontalScroll(scrollState)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (key in keys) {
            val label = key.trim()
            if (label.isEmpty()) continue
            when (label.uppercase()) {
                "CTRL" -> {
                    FilterChip(
                        selected = ctrlActive,
                        onClick = onToggleCtrl,
                        label = {
                            Text(
                                text = "CTRL",
                                fontFamily = FontFamily.Monospace,
                                color = if (ctrlActive) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    )
                }
                "ALT" -> {
                    FilterChip(
                        selected = altActive,
                        onClick = onToggleAlt,
                        label = {
                            Text(
                                text = "ALT",
                                fontFamily = FontFamily.Monospace,
                                color = if (altActive) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    )
                }
                else -> {
                    FilterChip(
                        selected = false,
                        onClick = { onKey(label) },
                        label = {
                            Text(
                                text = label,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        },
                    )
                }
            }
        }
    }
}
