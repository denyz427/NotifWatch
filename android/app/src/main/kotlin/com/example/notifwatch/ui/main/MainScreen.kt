package com.example.notifwatch.ui.main

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.notifwatch.R
import com.example.notifwatch.data.LinkStatus
import com.example.notifwatch.data.LiveStatus
import com.example.notifwatch.data.Mode
import com.example.notifwatch.data.Settings
import com.example.notifwatch.data.StatusLevel
import com.example.notifwatch.rules.Rule
import com.example.notifwatch.rules.RuleMqtt
import com.example.notifwatch.system.PermissionState
import com.example.notifwatch.telegram.TelegramChat
import com.example.notifwatch.ui.components.TelegramTestState
import com.example.notifwatch.ui.rules.RuleEditorDialog
import com.example.notifwatch.ui.theme.NotifWatchTheme
import kotlinx.coroutines.launch
import java.io.File

/** Connects [MainScreen] to its ViewModel and to the system (permission prompts, sharing). */
@Composable
fun MainRoute(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val onEvent = viewModel::onEvent

    // Permissions can change in system settings while the app is away: check again on every return.
    LifecycleResumeEffect(Unit) {
        onEvent(MainEvent.Resumed)
        onPauseOrDispose { }
    }
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onEvent(MainEvent.Resumed)
    }
    val chooserTitle = stringResource(R.string.log_share_chooser)

    MainScreen(
        state = state,
        onEvent = onEvent,
        onRequestNotificationPermission = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) requestPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        },
        onRequestLocalNetworkPermission = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) requestPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        },
        onShareLog = { shareLog(context, viewModel.logFile, chooserTitle) },
    )
}

/** The whole main screen as a function of [state]; previewable without a ViewModel. */
@Composable
fun MainScreen(
    state: MainUiState,
    onEvent: (MainEvent) -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestLocalNetworkPermission: () -> Unit,
    onShareLog: () -> Boolean,
) {
    val snackbar = remember { SnackbarHostState() }
    val message = state.message
    val messageText = message?.let { stringResource(it.id, *it.args.toTypedArray()) }
    LaunchedEffect(message) {
        if (messageText != null) {
            snackbar.showSnackbar(messageText)
            onEvent(MainEvent.MessageShown)
        }
    }
    val logEmpty = stringResource(R.string.log_nothing_to_share)
    val scope = rememberCoroutineScope()

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { innerPadding ->
        // Centred with a maximum width: full width on phones, readable lines on tablets.
        Box(
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StatusSection(state, onEvent)
                ModeButtons(state.settings.mode, onEvent)
                RecordSection(state.settings, onEvent)
                RulesSection(state.settings.rules, state.live.lastAction, onEvent)
                SoundSection(state.settings.alarm, onEvent)
                LogSection(state.log, onEvent, onShare = { if (!onShareLog()) scope.launch { snackbar.showSnackbar(logEmpty) } })
                MqttSection(state.mqttForm, state.mqttTest, state.live.mqtt, onEvent)
                TelegramSection(state.telegramForm, state.telegramTest, state.live, onEvent)
                PermissionsSection(
                    permissions = state.permissions,
                    brokerHosts = listOf(state.mqttForm.broker) + state.settings.rules.flatMap { rule -> (rule.mqttListen + rule.mqttSend).map { it.broker } },
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onRequestLocalNetworkPermission = onRequestLocalNetworkPermission,
                )
            }
        }
    }

    state.ruleEditor?.let { editor ->
        RuleEditorDialog(
            editor = editor,
            mainMqtt = state.settings.mqtt,
            mainTelegram = state.settings.telegram,
            onDismiss = { onEvent(MainEvent.CloseEditor) },
            onSave = { onEvent(MainEvent.SaveRule(it)) },
            onDuplicate = { onEvent(MainEvent.DuplicateRule(it)) },
            onDelete = { onEvent(MainEvent.DeleteRule(editor.rule.id)) },
            onOpenSettings = { onEvent(MainEvent.OpenSettings(it)) },
            onDraftChange = { onEvent(MainEvent.UpdateSettings(it)) },
            onDraftDone = { onEvent(MainEvent.ApplySettings) },
            onDraftDismiss = { onEvent(MainEvent.CloseSettings) },
            onTestMqtt = { onEvent(MainEvent.TestMqttSetting(it)) },
            onTestTelegram = { onEvent(MainEvent.TestTelegramSetting(it)) },
        )
    }
}

/**
 * Shares the log file through FileProvider: the receiving app gets read access to this one file
 * only, for as long as it needs it. Returns false when there is nothing to share.
 */
private fun shareLog(context: Context, file: File, chooserTitle: String): Boolean {
    if (!file.exists() || file.length() == 0L) return false
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // ClipData carries the read grant through the chooser to the app the user picks.
    send.clipData = ClipData.newRawUri("", uri)
    return try {
        context.startActivity(Intent.createChooser(send, chooserTitle))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

@Preview(name = "Monitoring", showBackground = true, heightDp = 2400)
@Composable
private fun MainScreenPreview() {
    NotifWatchTheme(darkTheme = false) {
        MainScreen(
            state = MainUiState(
                settings = Settings(
                    mode = Mode.MONITORING,
                    rules = listOf(
                        Rule(id = 1, name = "Price alert", keywordExpression = "(gold || silver) && rally", wholeWord = true),
                        Rule(
                            id = 2, name = "Laptop signal", watchMqtt = true, mqttCommand = "ring-now", sendTelegram = true,
                            mqttListen = listOf(RuleMqtt(id = 1, broker = "test.mosquitto.org", topic = "laptop/alarm")),
                        ),
                    ),
                ),
                permissions = PermissionState(batteryUnrestricted = false, asksPostNotifications = true),
                live = LiveStatus(
                    mqtt = listOf(
                        LinkStatus("mqtt-1", isMain = true, ruleNames = listOf("Price alert"), level = StatusLevel.OK, text = "Connected ws://broker.hivemq.com:8000/mqtt (publish only)"),
                        LinkStatus("mqtt-2", isMain = false, ruleNames = listOf("Laptop signal"), level = StatusLevel.PROBLEM, text = "Connection lost (reconnecting)"),
                    ),
                    serviceRunning = true,
                    listenerConnected = true,
                ),
            ),
            onEvent = {},
            onRequestNotificationPermission = {},
            onRequestLocalNetworkPermission = {},
            onShareLog = { true },
        )
    }
}

@Preview(name = "Off, dark", showBackground = true, heightDp = 1200)
@Composable
private fun MainScreenDarkPreview() {
    NotifWatchTheme(darkTheme = true) {
        MainScreen(
            state = MainUiState(settings = Settings(stoppedByForceStop = true)),
            onEvent = {},
            onRequestNotificationPermission = {},
            onRequestLocalNetworkPermission = {},
            onShareLog = { true },
        )
    }
}

@Preview(name = "Telegram and permissions", showBackground = true, heightDp = 1500)
@Composable
private fun ConnectionsPreview() {
    NotifWatchTheme(darkTheme = false) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TelegramSection(
                form = TelegramForm(token = "123456789:" + "x".repeat(35), allowedChats = "123456789"),
                test = TelegramTestState(report = "Bot @my_alarm_bot answers.\nChats that wrote to the bot recently:", chats = listOf(TelegramChat(987654321, "Ann Lee"))),
                live = LiveStatus(
                    telegram = listOf(LinkStatus("bot-1", isMain = true, ruleNames = emptyList(), level = StatusLevel.OK, text = "Listening as @my_alarm_bot")),
                    telegramLastMessage = "Ann Lee: alert GOLD",
                ),
                onEvent = {},
            )
            PermissionsSection(
                permissions = PermissionState(notificationAccess = false, batteryUnrestricted = false, asksPostNotifications = true, asksFullScreen = true, isAndroid17 = true, localNetwork = false),
                brokerHosts = listOf("192.168.1.10"),
                onRequestNotificationPermission = {},
                onRequestLocalNetworkPermission = {},
            )
        }
    }
}

