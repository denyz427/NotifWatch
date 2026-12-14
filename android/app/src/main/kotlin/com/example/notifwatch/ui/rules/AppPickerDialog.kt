package com.example.notifwatch.ui.rules

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.example.notifwatch.R
import com.example.notifwatch.data.InstalledApp
import com.example.notifwatch.data.InstalledApps
import com.example.notifwatch.ui.components.rememberHaptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Picks apps (by package). An empty selection means "all apps". */
@Composable
fun AppPickerDialog(selected: Set<String>, onDismiss: () -> Unit, onConfirm: (Set<String>) -> Unit) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    var checked by rememberSaveable { mutableStateOf(selected.toList()) }
    var query by rememberSaveable { mutableStateOf("") }
    val apps by produceState<List<InstalledApp>?>(initialValue = null) {
        val loaded = withContext(Dispatchers.IO) { InstalledApps.launchable(context) }
        // Selected packages without a launcher icon (or uninstalled) stay visible, so they can be unticked.
        val known = loaded.mapTo(HashSet()) { it.packageName }
        val missing = selected.filter { it !in known }.map { InstalledApp(it, it) }
        value = (loaded + missing).sortedBy { it.label.lowercase() }
    }
    val checkedSet = remember(checked) { checked.toHashSet() }
    val shown = remember(apps, query) {
        val all = apps.orEmpty()
        if (query.isBlank()) all
        else all.filter { it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.apps_title)) },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (checked.isEmpty()) stringResource(R.string.apps_all)
                        else pluralStringResource(R.plurals.apps_selected, checked.size, checked.size),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { checked = emptyList() }) { Text(stringResource(R.string.action_clear)) }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.apps_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (apps == null) {
                    Text(stringResource(R.string.apps_loading), Modifier.heightIn(min = 48.dp))
                } else {
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(shown, key = { it.packageName }) { app ->
                            val isChecked = app.packageName in checkedSet
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .toggleable(value = isChecked, role = Role.Checkbox) { on ->
                                        haptics.toggle(on)
                                        checked = if (on) checked + app.packageName else checked - app.packageName
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = isChecked, onCheckedChange = null)
                                Text(app.label, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(checked.toSet()) }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
