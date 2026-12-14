package com.example.notifwatch.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.notifwatch.R
import com.example.notifwatch.data.LinkStatus
import com.example.notifwatch.data.StatusLevel
import com.example.notifwatch.ui.theme.StatusColors

@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    badge: Pair<String, Color>? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                if (badge != null) Badge(badge.first, badge.second)
            }
            content()
        }
    }
}

@Composable
fun Badge(text: String, color: Color, modifier: Modifier = Modifier) {
    Surface(modifier, color = color, shape = MaterialTheme.shapes.small) {
        Text(
            text,
            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
    }
}

/** ✓ / ! / • badge for a status line (symbol and colour, never colour alone). */
@Composable
fun StatusBadge(level: StatusLevel, modifier: Modifier = Modifier) {
    when (level) {
        StatusLevel.OK -> Badge("✓", StatusColors.Monitoring, modifier)
        StatusLevel.PROBLEM -> Badge("!", StatusColors.Problem, modifier)
        StatusLevel.INFO -> Badge("•", StatusColors.Idle, modifier)
    }
}

/**
 * One status line per running MQTT connection or bot: badge, whose it is (the main settings or the
 * rules using it) and what it is doing. [idleText] when none runs.
 */
@Composable
fun LinkStatusLines(links: List<LinkStatus>, idleText: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (links.isEmpty()) {
            Row {
                StatusBadge(StatusLevel.INFO)
                Text(idleText, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
        for (link in links) {
            val owner = if (link.isMain) {
                stringResource(R.string.link_main)
            } else {
                link.ruleNames.take(MAX_NAMES_SHOWN).joinToString(", ") + if (link.ruleNames.size > MAX_NAMES_SHOWN) ", …" else ""
            }
            Row {
                StatusBadge(link.level)
                Text(
                    stringResource(R.string.link_status, owner, link.text.ifBlank { "…" }),
                    Modifier.padding(start = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

private const val MAX_NAMES_SHOWN = 3

/** A setting row with a switch; the whole row is one touch target. */
@Composable
fun SettingSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
) {
    val haptics = rememberHaptics()
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch) { on ->
                haptics.toggle(on)
                onCheckedChange(on)
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (supportingText != null) {
                Text(supportingText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** Filled when selected, outlined otherwise; shares a row equally with its siblings. */
@Composable
fun RowScope.ChoiceButton(
    text: String,
    selected: Boolean,
    selectedColor: Color,
    onClick: () -> Unit,
) {
    val padding = PaddingValues(horizontal = 4.dp, vertical = 10.dp)
    if (selected) {
        Button(
            onClick = onClick,
            modifier = Modifier.weight(1f),
            contentPadding = padding,
            colors = ButtonDefaults.buttonColors(containerColor = selectedColor, contentColor = Color.White),
        ) { Text(text, maxLines = 1, fontWeight = FontWeight.Bold) }
    } else {
        OutlinedButton(onClick = onClick, modifier = Modifier.weight(1f), contentPadding = padding) {
            Text(text, maxLines = 1)
        }
    }
}

@Composable
fun HintText(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = color)
}

@Composable
fun TextInput(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    isError: Boolean = false,
    supportingText: String? = null,
    singleLine: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = singleLine,
        isError = isError,
        supportingText = supportingText?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = modifier.fillMaxWidth(),
    )
}

/** A password-type field: hidden by default, keyboards do not learn it, a button shows it. */
@Composable
fun SecretInput(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    supportingText: String? = null,
) {
    var visible by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        isError = isError,
        supportingText = supportingText?.let { { Text(it) } },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = {
            TextButton(onClick = { visible = !visible }) {
                Text(stringResource(if (visible) R.string.action_hide else R.string.action_show))
            }
        },
        modifier = modifier.fillMaxWidth(),
    )
}

/** Permission row: ✓/✗, label, and "Enable" only while it is missing (never colour alone). */
@Composable
fun PermissionRow(label: String, granted: Boolean, onGrant: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (granted) "✓" else "✗",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (granted) StatusColors.Monitoring else MaterialTheme.colorScheme.error,
        )
        Text(label, Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.bodyMedium)
        if (granted) {
            Text(stringResource(R.string.common_on), style = MaterialTheme.typography.labelLarge, color = StatusColors.Monitoring)
        } else {
            Button(onClick = onGrant, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
                Text(stringResource(R.string.action_enable))
            }
        }
    }
}

/** Card background for monospace output (log, diagnosis). */
val OutputCardColors @Composable get() = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)

/** Digits only (no crash on parsing, no strange input), at most [maxDigits]. */
@Composable
fun NumberField(value: String, onChange: (String) -> Unit, maxDigits: Int, label: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = { input -> onChange(input.filter(Char::isDigit).take(maxDigits)) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}
