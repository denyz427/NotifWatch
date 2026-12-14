package com.example.notifwatch.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.notifwatch.AlarmService
import com.example.notifwatch.AppGraph
import com.example.notifwatch.R
import com.example.notifwatch.data.ConnectionTester
import com.example.notifwatch.data.Mode
import com.example.notifwatch.data.MqttSettings
import com.example.notifwatch.data.SecretStore.Secret
import com.example.notifwatch.data.TelegramSettings
import com.example.notifwatch.engine.ConnectionResolver
import com.example.notifwatch.rules.Rule
import com.example.notifwatch.rules.RuleTelegram
import com.example.notifwatch.system.PermissionState
import com.example.notifwatch.telegram.TelegramFormat
import com.example.notifwatch.ui.components.MqttTestState
import com.example.notifwatch.ui.components.TelegramTestState
import com.example.notifwatch.ui.rules.MainSecretsSet
import com.example.notifwatch.ui.rules.MqttSettingForm
import com.example.notifwatch.ui.rules.RuleConnections
import com.example.notifwatch.ui.rules.RuleEditorState
import com.example.notifwatch.ui.rules.TelegramSettingForm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * State and actions of the main screen. Settings come from [AppGraph.settings], the single source of
 * truth; this class adds the forms being typed, test results, the loaded log and the open rule editor.
 * It holds no Context: [readPermissions] and [tester] wrap the application context.
 */
class MainViewModel(
    private val graph: AppGraph,
    private val tester: ConnectionTester,
    private val readPermissions: () -> PermissionState,
) : ViewModel() {

    private data class ScreenState(
        val permissions: PermissionState = PermissionState(),
        val mqttForm: MqttForm = MqttForm(),
        val mqttTest: MqttTestState = MqttTestState(),
        val telegramForm: TelegramForm = TelegramForm(),
        val telegramTest: TelegramTestState = TelegramTestState(),
        val log: LogState = LogState(),
        val ruleEditor: RuleEditorState? = null,
        val message: UiMessage? = null,
    )

    private val screen = MutableStateFlow(ScreenState())

    /** Saving and deleting rules write rules and secrets in two steps; this keeps such writes apart. */
    private val ruleWrites = Mutex()

    val uiState: StateFlow<MainUiState> =
        combine(graph.settings.settings, graph.status.live, screen) { settings, live, s ->
            MainUiState(
                settings = settings,
                permissions = s.permissions,
                live = live,
                mqttForm = s.mqttForm,
                mqttTest = s.mqttTest,
                telegramForm = s.telegramForm,
                telegramTest = s.telegramTest,
                log = s.log,
                ruleEditor = s.ruleEditor,
                message = s.message,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MainUiState(settings = graph.settings.current))

    /** The recording log file, for sharing through FileProvider. */
    val logFile: File get() = graph.log.file

    init {
        loadForms()
        endRecordingOnTime()
    }

    fun onEvent(event: MainEvent) {
        when (event) {
            is MainEvent.SetMode -> graph.monitor.setMode(event.mode, event.recordMinutes)
            MainEvent.DismissForceStopNotice -> graph.settings.dismissForceStopNotice()
            is MainEvent.SetRecordPackages -> graph.settings.setRecordPackages(event.packages)

            is MainEvent.NewRule -> openEditor(
                Rule(
                    id = Rule.newId(graph.settings.current.rules),
                    name = event.defaultName,
                    mqttPublishMessage = event.defaultMessage,
                    telegramMessage = event.defaultMessage,
                ),
                isNew = true,
            )
            is MainEvent.EditRule -> openEditor(event.rule, isNew = false)
            MainEvent.CloseEditor -> screen.update { it.copy(ruleEditor = null) }
            is MainEvent.SaveRule -> saveRule(event.rule)
            is MainEvent.DeleteRule -> deleteRule(event.ruleId)
            is MainEvent.DuplicateRule -> duplicateRule(event.rule)
            is MainEvent.OpenSettings -> updateEditor {
                it.copy(draft = it.connections.draft(event.kind), mqttTests = emptyMap(), telegramTests = emptyMap())
            }
            is MainEvent.UpdateSettings -> updateEditor { it.copy(draft = event.draft) }
            MainEvent.ApplySettings -> updateEditor { editor ->
                val draft = editor.draft
                if (draft == null || !draft.isValid) editor else editor.copy(connections = editor.connections.apply(draft), draft = null)
            }
            MainEvent.CloseSettings -> updateEditor { it.copy(draft = null) }
            is MainEvent.TestMqttSetting -> testMqttSetting(event.form)
            is MainEvent.TestTelegramSetting -> testTelegramSetting(event.form)
            is MainEvent.ReorderRules -> graph.settings.setRules(event.rules)
            is MainEvent.ToggleRule -> graph.settings.setRules(
                graph.settings.current.rules.map { if (it.id == event.ruleId) it.copy(enabled = event.enabled) else it }
            )

            is MainEvent.SetAlarm -> graph.settings.setAlarm(event.alarm)
            MainEvent.TestAlarm -> AlarmService.test(graph.appContext)

            MainEvent.LoadLog -> viewModelScope.launch {
                val (text, size) = withContext(Dispatchers.IO) { graph.log.readTail() to graph.log.sizeBytes() }
                screen.update { it.copy(log = LogState(text, size)) }
            }
            MainEvent.ClearLog -> viewModelScope.launch {
                withContext(Dispatchers.IO) { graph.log.clear() }
                screen.update { it.copy(log = LogState()) }
            }

            is MainEvent.EditMqtt -> screen.update { it.copy(mqttForm = event.form) }
            MainEvent.SaveMqtt -> saveMqtt(screen.value.mqttForm)
            MainEvent.TestMqtt -> testMqtt()
            MainEvent.ApplyMqttFix -> applyMqttFix()

            is MainEvent.EditTelegram -> screen.update { it.copy(telegramForm = event.form) }
            MainEvent.SaveTelegram -> saveTelegram()
            MainEvent.TestTelegram -> testTelegram()
            is MainEvent.AllowTelegramChat -> allowTelegramChat(event.chatId)

            MainEvent.Resumed -> refreshOnResume()
            MainEvent.MessageShown -> screen.update { it.copy(message = null) }
        }
    }

    private fun show(id: Int, vararg args: Any) = screen.update { it.copy(message = UiMessage(id, args.toList())) }

    private inline fun updateEditor(crossinline change: (RuleEditorState) -> RuleEditorState) =
        screen.update { state -> state.copy(ruleEditor = state.ruleEditor?.let(change)) }

    /** Opens the editor once the rule's secrets are decrypted (a few ms), so they never show empty by mistake. */
    private fun openEditor(rule: Rule, isNew: Boolean) = viewModelScope.launch {
        val (secrets, mainSet) = withContext(Dispatchers.IO) {
            val stored = if (isNew) emptyMap() else graph.secrets.forRule(rule.id, rule.settingIds)
            stored to MainSecretsSet(
                mqttPassword = graph.secrets.isSet(Secret.MQTT_PASSWORD),
                mqttSharedSecret = graph.secrets.isSet(Secret.MQTT_SHARED_SECRET),
                telegramToken = graph.secrets.isSet(Secret.TELEGRAM_TOKEN),
            )
        }
        screen.update {
            it.copy(ruleEditor = RuleEditorState(rule, isNew, RuleConnections.of(rule, secrets), storedSecrets = secrets, mainSecretsSet = mainSet))
        }
    }

    /**
     * Stores the rule's secrets (encryption: background), then the rule. The monitoring service waits
     * for both before it reconnects. The rule list itself is only changed on the main thread, like
     * every other rule change, so none of them can overwrite another.
     */
    private fun saveRule(fields: Rule) {
        val editor = screen.value.ruleEditor ?: return
        val rule = editor.connections.applyTo(fields)
        val secrets = editor.connections.secrets
        screen.update { it.copy(ruleEditor = null) }
        viewModelScope.launch {
            ruleWrites.withLock {
                val stored = secrets == editor.storedSecrets ||
                    withContext(Dispatchers.IO) { graph.secrets.putForRule(rule.id, secrets) }
                // A failed write changes nothing: then the connection settings stay those the stored secrets
                // belong to, so an old password never goes to a new broker. The rule's other fields are saved.
                val saved = if (stored) rule else RuleConnections.of(editor.rule, editor.storedSecrets).applyTo(fields)
                val rules = graph.settings.current.rules
                graph.settings.setRules(if (rules.any { it.id == saved.id }) rules.map { if (it.id == saved.id) saved else it } else rules + saved)
                if (!stored) show(R.string.secret_save_failed)
            }
        }
    }

    /**
     * Saves a copy of the rule as shown in the editor (already renamed by the editor), right below the
     * original, with its connection settings and their secrets. The original keeps what was saved before.
     */
    private fun duplicateRule(fields: Rule) {
        val editor = screen.value.ruleEditor ?: return
        val secrets = editor.connections.secrets
        screen.update { it.copy(ruleEditor = null) }
        viewModelScope.launch {
            ruleWrites.withLock {
                val rules = graph.settings.current.rules
                val copy = editor.connections.applyTo(fields).copy(id = Rule.newId(rules))
                val stored = secrets.isEmpty() || withContext(Dispatchers.IO) { graph.secrets.putForRule(copy.id, secrets) }
                val at = rules.indexOfFirst { it.id == fields.id }.let { if (it < 0) rules.size else it + 1 }
                graph.settings.setRules(rules.toMutableList().apply { add(at, copy) })
                if (stored) show(R.string.rule_duplicated, copy.name) else show(R.string.secret_save_failed)
            }
        }
    }

    /** Deletes the rule, then its secrets. */
    private fun deleteRule(ruleId: Long) {
        screen.update { it.copy(ruleEditor = null) }
        viewModelScope.launch {
            ruleWrites.withLock {
                graph.settings.setRules(graph.settings.current.rules.filter { it.id != ruleId })
                deleteOrphanSecrets()
            }
        }
    }

    /** Deletes the secrets of rules that no longer exist. Call while holding [ruleWrites]. */
    private suspend fun deleteOrphanSecrets() = withContext(Dispatchers.IO) {
        graph.secrets.retainRules(graph.settings.current.rules.mapTo(HashSet()) { it.id })
    }

    /** Tests one MQTT setting as typed, completed with the saved main settings, exactly as MONITOR would use it. */
    private fun testMqttSetting(form: MqttSettingForm) {
        val editor = screen.value.ruleEditor ?: return
        val listen = editor.draft?.kind?.isListen ?: return
        val ruleId = editor.rule.id
        viewModelScope.launch {
            val main = graph.settings.current.mqtt
            // A send setting is tested without subscribing (topic ""): publishing is what it does.
            val route = withContext(Dispatchers.IO) {
                val mainSecrets = graph.secrets.defaults()
                if (listen) ConnectionResolver.mqttListen(form.toSetting(), form.toSecrets(), main, mainSecrets)
                else ConnectionResolver.mqttSend(form.toSetting().copy(topic = ""), form.toSecrets(), "", main, mainSecrets)
            } ?: return@launch
            setMqttTest(ruleId, form.id, MqttTestState(running = true))
            val endpoint = route.link.endpoint
            val diagnosis = tester.diagnoseMqtt(endpoint.uri, endpoint.port, endpoint.scheme, route.topic, route.link.user, route.link.password)
            setMqttTest(ruleId, form.id, MqttTestState(false, diagnosis.report, diagnosis.workingEndpoint, diagnosis.differsFromSettings))
        }
    }

    /** Tests one Telegram setting as typed: the bot, the chats that wrote to it and (send settings) a test message. */
    private fun testTelegramSetting(form: TelegramSettingForm) {
        val editor = screen.value.ruleEditor ?: return
        val listen = editor.draft?.kind?.isListen ?: return
        val ruleId = editor.rule.id
        viewModelScope.launch {
            val main = graph.settings.current.telegram
            val (token, sendTo) = withContext(Dispatchers.IO) {
                val mainSecrets = graph.secrets.defaults()
                if (listen) ConnectionResolver.telegramListen(form.toSetting(), form.toSecrets(), main, mainSecrets)?.let { it.token to emptyList() }
                else ConnectionResolver.telegramSend(form.toSetting(), form.toSecrets(), main, mainSecrets)?.let { it.token to it.chats }
            } ?: return@launch
            setTelegramTest(ruleId, form.id, TelegramTestState(running = true))
            val result = tester.testTelegram(token, readChats = !isPolledNow(token), sendTo = sendTo)
            setTelegramTest(ruleId, form.id, TelegramTestState(false, result.report, result.chats))
        }
    }

    /** Stores a test result, unless the editor was closed or another rule opened meanwhile. */
    private fun setMqttTest(ruleId: Long, settingId: Int, test: MqttTestState) = updateEditor {
        if (it.rule.id != ruleId) it else it.copy(mqttTests = it.mqttTests + (settingId to test))
    }

    private fun setTelegramTest(ruleId: Long, settingId: Int, test: TelegramTestState) = updateEditor {
        if (it.rule.id != ruleId) it else it.copy(telegramTests = it.telegramTests + (settingId to test))
    }

    /** While MONITOR reads a bot, a second reader would make Telegram answer 409 to one of them. */
    private fun isPolledNow(token: String): Boolean {
        val botId = TelegramFormat.botId(token) ?: return false
        return graph.status.isServiceRunning && botId in graph.status.live.value.pollingBotIds
    }

    /** Loads the saved MQTT and Telegram settings into the forms; secrets are decrypted off the main thread. */
    private fun loadForms() = viewModelScope.launch {
        // Secrets left behind when the app stopped in the middle of saving or deleting a rule.
        ruleWrites.withLock { deleteOrphanSecrets() }
        val settings = graph.settings.current
        val (password, sharedSecret, token) = withContext(Dispatchers.IO) {
            Triple(
                graph.secrets.get(Secret.MQTT_PASSWORD),
                graph.secrets.get(Secret.MQTT_SHARED_SECRET),
                graph.secrets.get(Secret.TELEGRAM_TOKEN),
            )
        }
        screen.update {
            it.copy(
                mqttForm = MqttForm(
                    broker = settings.mqtt.broker,
                    port = settings.mqtt.port.toString(),
                    scheme = settings.mqtt.scheme,
                    topic = settings.mqtt.topic,
                    user = settings.mqtt.user,
                    password = password,
                    sharedSecret = sharedSecret,
                ),
                telegramForm = TelegramForm(
                    token = token,
                    allowedChats = settings.telegram.allowedChatIds.joinToString(", "),
                    defaultChat = settings.telegram.defaultChat,
                ),
            )
        }
    }

    private fun saveMqtt(form: MqttForm, quiet: Boolean = false) = viewModelScope.launch {
        val stored = withContext(Dispatchers.IO) {
            // Secrets first, all or none: a failed write changes nothing, so an old password never meets a new broker.
            graph.secrets.put(mapOf(Secret.MQTT_PASSWORD to form.password, Secret.MQTT_SHARED_SECRET to form.sharedSecret))
                .also { if (it) graph.settings.setMqtt(MqttSettings(form.broker.trim(), form.portNumber, form.scheme, form.topic.trim(), form.user.trim())) }
        }
        if (!stored) show(R.string.secret_save_failed) else if (!quiet) show(R.string.mqtt_saved)
    }

    private fun testMqtt() {
        val form = screen.value.mqttForm
        screen.update { it.copy(mqttTest = MqttTestState(running = true)) }
        viewModelScope.launch {
            val result = tester.diagnoseMqtt(form.broker, form.portNumber, form.scheme, form.topic, form.user, form.password)
            screen.update {
                it.copy(mqttTest = MqttTestState(false, result.report, result.workingEndpoint, result.differsFromSettings))
            }
        }
    }

    /** "Apply and save": takes the host, scheme and port that worked in the test. */
    private fun applyMqttFix() {
        val fix = screen.value.mqttTest.workingEndpoint ?: return
        val form = screen.value.mqttForm.copy(broker = fix.host, scheme = fix.scheme, port = fix.port.toString())
        screen.update { it.copy(mqttForm = form, mqttTest = it.mqttTest.copy(differsFromSettings = false)) }
        saveMqtt(form, quiet = true)
        show(R.string.mqtt_applied, fix.uri)
    }

    private fun saveTelegram() {
        val form = screen.value.telegramForm
        val token = form.token.trim()
        if (!form.tokenLooksValid) return show(R.string.telegram_token_invalid)
        if (!form.defaultChatLooksValid) return show(R.string.editor_error_chat)
        if (TelegramFormat.hasInvalidChatIds(form.allowedChats)) return show(R.string.telegram_allowed_chats_invalid)
        val chats = TelegramFormat.parseChatIds(form.allowedChats)
        viewModelScope.launch {
            val stored = withContext(Dispatchers.IO) {
                // Version 2.0's single message offset belongs to the bot being replaced.
                val oldToken = graph.secrets.get(Secret.TELEGRAM_TOKEN)
                if (oldToken != token) graph.appState.adoptLegacyTelegramOffset(TelegramFormat.botId(oldToken))
                graph.settings.setTelegram(TelegramSettings(chats, form.defaultChat.trim()))
                graph.secrets.put(Secret.TELEGRAM_TOKEN, token)
            }
            screen.update { it.copy(telegramForm = form.copy(token = token, allowedChats = chats.joinToString(", "))) }
            show(if (stored) R.string.telegram_saved else R.string.secret_save_failed)
        }
    }

    private fun testTelegram() {
        val form = screen.value.telegramForm
        val token = form.token.trim()
        if (token.isEmpty() || !TelegramFormat.isValidToken(token)) return show(R.string.telegram_token_invalid)
        val sendTo = ConnectionResolver.sendChats(RuleTelegram(0), TelegramSettings(TelegramFormat.parseChatIds(form.allowedChats), form.defaultChat.trim()))
        screen.update { it.copy(telegramTest = TelegramTestState(running = true)) }
        viewModelScope.launch {
            val result = tester.testTelegram(token, readChats = !isPolledNow(token), sendTo = sendTo)
            screen.update { it.copy(telegramTest = TelegramTestState(false, result.report, result.chats)) }
        }
    }

    private fun allowTelegramChat(chatId: Long) {
        val telegram = graph.settings.current.telegram
        if (chatId !in telegram.allowedChatIds) {
            graph.settings.setTelegram(telegram.copy(allowedChatIds = telegram.allowedChatIds + chatId))
        }
        if (graph.status.live.value.telegramUnknownChat?.id == chatId) graph.status.setTelegramUnknownChat(null)
        screen.update {
            val ids = (TelegramFormat.parseChatIds(it.telegramForm.allowedChats) + chatId).distinct()
            it.copy(telegramForm = it.telegramForm.copy(allowedChats = ids.joinToString(", ")))
        }
        show(R.string.telegram_chat_allowed, chatId)
    }

    private fun refreshOnResume() = viewModelScope.launch {
        val (permissions, logSize) = withContext(Dispatchers.IO) { readPermissions() to graph.log.sizeBytes() }
        screen.update { it.copy(permissions = permissions, log = it.log.copy(sizeBytes = logSize)) }
    }

    /** Switches a timed recording OFF on time even if no notification arrives to notice it. */
    private fun endRecordingOnTime() = viewModelScope.launch {
        graph.settings.settings
            .map { it.mode to it.recordUntilMs }
            .distinctUntilChanged()
            .collectLatest { (mode, until) ->
                if (mode != Mode.RECORDING || until <= 0) return@collectLatest
                delay((until - System.currentTimeMillis()).coerceAtLeast(0))
                graph.monitor.expireRecordingIfDue()
            }
    }
}
