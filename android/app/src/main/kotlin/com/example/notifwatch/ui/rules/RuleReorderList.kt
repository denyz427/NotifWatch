package com.example.notifwatch.ui.rules

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.notifwatch.R
import com.example.notifwatch.rules.Rule
import com.example.notifwatch.ui.components.rememberHaptics
import com.example.notifwatch.ui.theme.StatusColors
import kotlin.math.roundToInt

private const val NO_DRAG = Long.MIN_VALUE

/**
 * The rule list. Reorder with the ▲▼ buttons (they never fight with scrolling) or long-press the ⠿
 * handle and drag. A plain Column, not a LazyColumn: the list sits inside the scrolling main screen
 * and holds a few dozen rules at most.
 */
@Composable
fun RuleReorderList(
    rules: List<Rule>,
    onReorder: (List<Rule>) -> Unit,
    onToggle: (Rule, Boolean) -> Unit,
    onEdit: (Rule) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Working copy, so rows move smoothly while dragging without saving on every step.
    val workingState = remember(rules) { mutableStateOf(rules) }
    var working by workingState
    // A row's drag gesture keeps running while the list recomposes: it reads these to reach the
    // current values, or a later drag would save an old list and undo changes made in between.
    val currentWorking by rememberUpdatedState(workingState)
    val currentRules by rememberUpdatedState(rules)
    val currentOnReorder by rememberUpdatedState(onReorder)
    var draggedId by remember { mutableLongStateOf(NO_DRAG) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val rowHeights = remember { mutableStateMapOf<Long, Int>() }
    val haptics = rememberHaptics()

    fun move(from: Int, to: Int) {
        if (from !in working.indices || to !in working.indices) return
        working = working.toMutableList().apply { add(to, removeAt(from)) }
        onReorder(working)
    }

    Column(modifier) {
        working.forEachIndexed { index, rule ->
            // Keyed by rule id: when rows change places during a drag, each row (and the gesture running
            // in it) moves with its rule. Without the key the gesture restarts after one step, the row
            // snaps back and the rest of the swipe scrolls the screen.
            key(rule.id) {
                val dragging = rule.id == draggedId
                val elevation by animateFloatAsState(if (dragging) 10f else 0f, label = "elevation")
                val scale by animateFloatAsState(if (dragging) 1.03f else 1f, label = "scale")
                val background = when {
                    dragging -> MaterialTheme.colorScheme.secondaryContainer
                    rule.enabled -> StatusColors.Monitoring.copy(alpha = 0.12f)
                    else -> StatusColors.Problem.copy(alpha = 0.08f)
                }

                Row(
                    Modifier
                        .fillMaxWidth()
                        .zIndex(if (dragging) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (dragging) dragOffset else 0f
                            scaleX = scale
                            scaleY = scale
                        }
                        .padding(vertical = 3.dp)
                        .shadow(elevation.dp, RoundedCornerShape(10.dp))
                        .onSizeChanged { rowHeights[rule.id] = it.height }
                        .clip(RoundedCornerShape(10.dp))
                        .background(background)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val handleDescription = stringResource(R.string.rules_drag_handle)
                    Box(
                        Modifier
                            .size(48.dp)
                            .semantics { contentDescription = handleDescription }
                            .pointerInput(rule.id) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        draggedId = rule.id
                                        dragOffset = 0f
                                        haptics.longPress()
                                    },
                                    onDragEnd = {
                                        currentOnReorder(currentWorking.value)
                                        draggedId = NO_DRAG
                                        dragOffset = 0f
                                    },
                                    onDragCancel = {
                                        currentWorking.value = currentRules
                                        draggedId = NO_DRAG
                                        dragOffset = 0f
                                    },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        val list = currentWorking.value
                                        val from = list.indexOfFirst { it.id == draggedId }
                                        val height = rowHeights[draggedId] ?: 0
                                        if (from < 0 || height <= 0) return@detectDragGesturesAfterLongPress
                                        dragOffset += amount.y
                                        val steps = (dragOffset / height).roundToInt()
                                        val to = from + steps
                                        if (steps != 0 && to in list.indices) {
                                            currentWorking.value = list.toMutableList().apply { add(to, removeAt(from)) }
                                            dragOffset -= steps * height
                                            haptics.tick()
                                        }
                                    },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("⠿", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    Column(Modifier.weight(1f).clickable { onEdit(rule) }.padding(vertical = 4.dp)) {
                        Text(
                            rule.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = if (rule.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(ruleSummary(rule), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    IconButton(onClick = { move(index, index - 1) }, enabled = index > 0) {
                        Icon(painterResource(android.R.drawable.arrow_up_float), contentDescription = stringResource(R.string.rules_move_up))
                    }
                    IconButton(onClick = { move(index, index + 1) }, enabled = index < working.lastIndex) {
                        Icon(painterResource(android.R.drawable.arrow_down_float), contentDescription = stringResource(R.string.rules_move_down))
                    }
                    val switchDescription = stringResource(R.string.rules_enabled)
                    Switch(
                        checked = rule.enabled,
                        onCheckedChange = {
                            haptics.toggle(it)
                            onToggle(rule, it)
                        },
                        modifier = Modifier.semantics { contentDescription = switchDescription },
                    )
                }
            }
        }
    }
}

/** One line under the rule name: its keywords and what it does. */
@Composable
private fun ruleSummary(rule: Rule): String {
    val parts = ArrayList<String>()
    if (rule.keywordExpression.isNotBlank()) {
        parts += if (rule.keywordExpression.length > 28) rule.keywordExpression.take(27) + "…" else rule.keywordExpression
        // Where keywords are looked for; without keywords these settings do nothing.
        if (rule.watchNotifications) {
            parts += if (rule.appPackages.isEmpty()) stringResource(R.string.rule_summary_all_apps)
            else pluralStringResource(R.plurals.rule_summary_apps, rule.appPackages.size, rule.appPackages.size)
        }
        if (rule.watchTelegram) parts += stringResource(R.string.rule_summary_telegram)
    }
    if (rule.watchMqtt && rule.mqttCommand.isNotBlank()) parts += stringResource(R.string.rule_summary_mqtt_command)
    if (rule.exclusions.isNotEmpty()) parts += pluralStringResource(R.plurals.rule_summary_exceptions, rule.exclusions.size, rule.exclusions.size)
    if (rule.wholeWord) parts += stringResource(R.string.rule_summary_whole_word)
    if (!rule.ringAlarm) {
        parts += stringResource(R.string.rule_summary_no_alarm)
    } else {
        when (rule.soundUri) {
            "" -> Unit
            Rule.SOUND_NONE -> parts += stringResource(R.string.rule_summary_no_sound)
            else -> parts += stringResource(R.string.rule_summary_custom_sound)
        }
        if (rule.alarmSeconds > 0) parts += "%d:%02d".format(rule.alarmSeconds / 60, rule.alarmSeconds % 60)
    }
    if (rule.publishMqtt) parts += stringResource(R.string.rule_summary_publishes)
    if (rule.sendTelegram) parts += stringResource(R.string.rule_summary_sends_telegram)
    return parts.joinToString(" · ")
}
