package com.example.notifwatch.ui.main

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.example.notifwatch.R
import com.example.notifwatch.rules.Rule
import com.example.notifwatch.ui.components.HintText
import com.example.notifwatch.ui.components.SectionCard
import com.example.notifwatch.ui.rules.RuleReorderList

@Composable
fun RulesSection(rules: List<Rule>, lastAction: String, onEvent: (MainEvent) -> Unit, modifier: Modifier = Modifier) {
    val defaultName = stringResource(R.string.editor_new_rule_name)
    val defaultMessage = stringResource(R.string.editor_default_message)
    SectionCard(title = stringResource(R.string.rules_title), modifier = modifier) {
        if (rules.isEmpty()) HintText(stringResource(R.string.rules_empty), color = MaterialTheme.colorScheme.error)
        RuleReorderList(
            rules = rules,
            onReorder = { onEvent(MainEvent.ReorderRules(it)) },
            onToggle = { rule, enabled -> onEvent(MainEvent.ToggleRule(rule.id, enabled)) },
            onEdit = { onEvent(MainEvent.EditRule(it)) },
        )
        Button(onClick = { onEvent(MainEvent.NewRule(defaultName, defaultMessage)) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.rules_add))
        }
        HintText(stringResource(R.string.rules_hint))
        if (lastAction.isNotEmpty()) HintText(stringResource(R.string.last_action, lastAction))
    }
}
