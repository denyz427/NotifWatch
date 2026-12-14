package com.example.notifwatch.ui.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.notifwatch.R
import com.example.notifwatch.data.LiveStatus
import com.example.notifwatch.ui.components.ChatRow
import com.example.notifwatch.ui.components.HintText
import com.example.notifwatch.ui.components.LinkStatusLines
import com.example.notifwatch.ui.components.SecretInput
import com.example.notifwatch.ui.components.SectionCard
import com.example.notifwatch.ui.components.TelegramTestState
import com.example.notifwatch.ui.components.TestReport
import com.example.notifwatch.ui.components.TextInput
import com.example.notifwatch.ui.theme.StatusColors

/**
 * The main bot: token, which chats may fire rules, where rule messages go, live status. Every rule
 * uses these for the fields its own Telegram settings leave empty.
 */
@Composable
fun TelegramSection(
    form: TelegramForm,
    test: TelegramTestState,
    live: LiveStatus,
    onEvent: (MainEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    fun edit(changed: TelegramForm) = onEvent(MainEvent.EditTelegram(changed))

    SectionCard(
        title = stringResource(R.string.telegram_title),
        modifier = modifier,
        badge = if (form.token.isNotBlank()) stringResource(R.string.common_on) to StatusColors.Monitoring else null,
    ) {
        HintText(stringResource(R.string.telegram_intro))
        SecretInput(
            form.token,
            { edit(form.copy(token = it.take(100))) },
            stringResource(R.string.telegram_token),
            isError = !form.tokenLooksValid,
            supportingText = if (!form.tokenLooksValid) stringResource(R.string.telegram_token_invalid) else null,
        )
        TextInput(
            form.allowedChats,
            { edit(form.copy(allowedChats = it.take(500))) },
            stringResource(R.string.telegram_allowed_chats),
            supportingText = stringResource(R.string.telegram_allowed_chats_hint),
        )
        TextInput(
            form.defaultChat,
            { edit(form.copy(defaultChat = it.take(40))) },
            stringResource(R.string.telegram_default_chat),
            isError = !form.defaultChatLooksValid,
            supportingText = stringResource(if (form.defaultChatLooksValid) R.string.telegram_default_chat_hint else R.string.editor_error_chat),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onEvent(MainEvent.SaveTelegram) }, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.action_save), maxLines = 1)
            }
            OutlinedButton(onClick = { onEvent(MainEvent.TestTelegram) }, enabled = !test.running, modifier = Modifier.weight(1f)) {
                Text(stringResource(if (test.running) R.string.telegram_testing else R.string.telegram_test), maxLines = 1)
            }
        }
        TestReport(test.report)
        for (chat in test.chats) ChatRow(chat, onAllow = { onEvent(MainEvent.AllowTelegramChat(chat.id)) })
        live.telegramUnknownChat?.let { chat -> ChatRow(chat, onAllow = { onEvent(MainEvent.AllowTelegramChat(chat.id)) }) }

        LinkStatusLines(live.telegram, idleText = stringResource(R.string.telegram_status_idle))
        if (live.telegramLastMessage.isNotBlank()) HintText(stringResource(R.string.telegram_last, live.telegramLastMessage))
    }
}
