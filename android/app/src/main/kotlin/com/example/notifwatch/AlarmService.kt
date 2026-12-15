package com.example.notifwatch

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import com.example.notifwatch.alarm.AlarmPlayer
import com.example.notifwatch.alarm.AlarmRequest
import com.example.notifwatch.alarm.AppNotifications
import com.example.notifwatch.data.ConnectionSecrets
import com.example.notifwatch.data.LinkStatus
import com.example.notifwatch.data.Mode
import com.example.notifwatch.data.Settings
import com.example.notifwatch.data.StatusLevel
import com.example.notifwatch.engine.BotPlan
import com.example.notifwatch.engine.ConnectionPlan
import com.example.notifwatch.engine.MonitorActions
import com.example.notifwatch.engine.MqttLink
import com.example.notifwatch.engine.MqttLinkPlan
import com.example.notifwatch.engine.Routing
import com.example.notifwatch.mqtt.MqttConnection
import com.example.notifwatch.rules.Rule
import com.example.notifwatch.telegram.TelegramApi
import com.example.notifwatch.telegram.TelegramFormat
import com.example.notifwatch.telegram.TelegramPoller
import com.example.notifwatch.telegram.TelegramResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * The foreground service that runs while MONITOR is on. It owns the alarm ([AlarmPlayer]), the MQTT
 * connections and the Telegram pollers (one per distinct broker login and bot, see [ConnectionPlan])
 * and performs rule actions ([MonitorActions]). Outside MONITOR it only rings a test alarm, then stops.
 * Android 17 allows background alarm audio here because the service is started while the app is on
 * screen (while-in-use rights) or, after a restart or update, through the USE_EXACT_ALARM waiver.
 * Never rename this class: pending intents of shown notifications point to it.
 */
class AlarmService : Service(), MonitorActions {

    private val graph by lazy { appGraph }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var player: AlarmPlayer

    // Decrypting secrets takes milliseconds and Telegram calls take seconds: never on the main thread.
    private val setupExecutor: ExecutorService = singleThread("notifwatch-setup")
    private val telegramSender: ExecutorService = singleThread("notifwatch-telegram-send")

    // Main thread only.
    private var settingsJob: Job? = null
    private var inForeground = false
    private var currentAlarm: AlarmRequest? = null
    private var screenOffReceiver: BroadcastReceiver? = null
    private var nextLinkNumber = 1

    // Written on the main thread, read from background threads (publishing).
    @Volatile private var mqttLinks: Map<MqttLink, RunningMqtt> = emptyMap()
    private var bots: Map<String, RunningBot> = emptyMap()

    /** A running MQTT connection; restarted only when its topics change. */
    private class RunningMqtt(val statusId: String, val plan: MqttLinkPlan, val connection: MqttConnection)

    /** A bot in use; its poller (null: the bot only sends) restarts only when what it reads changes. */
    private class RunningBot(val statusId: String, val plan: BotPlan, val acceptSinceMs: Long, val poller: TelegramPoller?)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AppNotifications.createChannels(this)
        player = AlarmPlayer.create(this) { mainHandler.post(::onAlarmFinished) }
        instance = this
        graph.status.setServiceRunning(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires startForeground soon after startForegroundService: do it first.
        if (!enterForeground()) {
            AppNotifications.postNotice(
                this,
                getString(R.string.notice_monitoring_stopped_title),
                getString(R.string.notice_monitoring_stopped_text),
            )
            stopSelf()
            return START_NOT_STICKY
        }
        val action = intent?.action
        when (action) {
            ACTION_STOP_ALARM -> stopAlarm()
            ACTION_TEST -> ring(AlarmRequest(getString(R.string.test_alarm_rule), getString(R.string.test_alarm_label), "", 0))
            ACTION_RING -> intent.toAlarmRequest()?.let(::ring)
            ACTION_TURN_OFF -> {
                graph.monitor.turnOff()
                return START_NOT_STICKY
            }
        }
        val monitoring = graph.settings.current.mode == Mode.MONITORING
        if (monitoring) {
            graph.engine.actions = this
            observeSettings()
        } else if (action != ACTION_TEST && action != ACTION_RING && currentAlarm == null) {
            stopSelf()
        }
        // Sticky only while monitoring: Android then restarts the service if it had to kill it.
        return if (monitoring) START_STICKY else START_NOT_STICKY
    }

    override fun onDestroy() {
        if (graph.engine.actions === this) {
            graph.engine.actions = null
            graph.engine.routing = Routing.EMPTY
        }
        if (instance === this) instance = null
        scope.cancel()
        mqttLinks.values.forEach { it.connection.stop() }
        bots.values.forEach { it.poller?.stop() }
        player.release()
        unwatchScreenOff()
        getSystemService(NotificationManager::class.java)?.cancel(AppNotifications.ID_ALARM)
        graph.status.setAlarmRinging(false)     // closes the alarm screen
        setupExecutor.shutdownNow()
        telegramSender.shutdown()
        graph.status.setServiceRunning(false)
        graph.status.clearConnections()
        super.onDestroy()
    }

    private fun enterForeground(): Boolean {
        if (inForeground) return true
        val notification = AppNotifications.monitoring(this, sourcesText())
        inForeground = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(AppNotifications.ID_MONITORING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(AppNotifications.ID_MONITORING, notification)
            }
            true
        } catch (e: IllegalStateException) {
            false     // ForegroundServiceStartNotAllowedException: started from the background without exemption
        } catch (e: SecurityException) {
            false
        }
        return inForeground
    }

    private fun updateMonitoringNotification() {
        if (!inForeground) return
        getSystemService(NotificationManager::class.java)
            ?.notify(AppNotifications.ID_MONITORING, AppNotifications.monitoring(this, sourcesText()))
    }

    private fun sourcesText(): String {
        if (graph.settings.current.mode != Mode.MONITORING) return getString(R.string.notification_monitoring_test)
        val sources = buildList {
            add(getString(R.string.source_notifications_plural))
            if (mqttLinks.isNotEmpty()) add(getString(R.string.source_mqtt))
            if (bots.values.any { it.poller != null }) add(getString(R.string.source_telegram))
        }
        return getString(R.string.notification_monitoring_text, sources.joinToString(" · "))
    }

    private fun observeSettings() {
        if (settingsJob != null) return
        settingsJob = scope.launch {
            // collectLatest + delay: a change made of several writes (a rule and its secrets) is applied
            // once, after the last write, never half-done (such as a new broker with the old password).
            combine(graph.settings.settings, graph.secrets.version) { settings, _ -> settings }
                .collectLatest { settings ->
                    delay(RECONFIGURE_DELAY_MS)
                    refreshConnections(settings)
                }
        }
    }

    /** Works out which connections the settings need (in the background), then applies the change. */
    private fun refreshConnections(settings: Settings) {
        runOn(setupExecutor) {
            val plan = if (settings.mode == Mode.MONITORING) buildPlan(settings) else ConnectionPlan.EMPTY
            mainHandler.post { applyPlan(plan, settings.monitoringSinceMs) }
        }
    }

    /** Decrypts the secrets the rules need and groups the rules by connection (setup thread). */
    private fun buildPlan(settings: Settings): ConnectionPlan {
        val mainSecrets = graph.secrets.defaults()
        // Each rule's secrets are decrypted at most once per plan.
        val ruleSecrets = HashMap<Long, Map<Int, ConnectionSecrets>>()
        fun secretsOf(rule: Rule) = ruleSecrets.getOrPut(rule.id) { graph.secrets.forRule(rule.id, rule.settingIds) }
        val plan = ConnectionPlan.build(settings.rules, settings.mqtt, settings.telegram, mainSecrets, ::secretsOf)

        // Telegram offsets: version 2.0's single offset goes to the main bot; bots no rule names are forgotten.
        val mainBotId = TelegramFormat.botId(mainSecrets.telegramToken.trim())
        graph.appState.adoptLegacyTelegramOffset(mainBotId)
        val usedBotIds = HashSet<Long>()
        for (rule in settings.rules) {
            secretsOf(rule).values.mapNotNullTo(usedBotIds) { TelegramFormat.botId(it.telegramToken.trim()) }
        }
        mainBotId?.let(usedBotIds::add)
        graph.appState.retainTelegramOffsets(usedBotIds)
        return plan
    }

    private fun applyPlan(plan: ConnectionPlan, monitoringSinceMs: Long) {
        if (instance !== this) return
        // Routes first: a message that arrives on a new connection already finds its rule.
        graph.engine.routing = plan.routing
        mqttLinks = applyMqttPlan(plan.mqttLinks)
        bots = applyBotPlan(plan.bots, monitoringSinceMs)
        updateMonitoringNotification()
    }

    /**
     * Keeps the connections whose topics did not change, stops those no rule needs, starts new ones.
     * Status lines are listed before anything starts, so every first status message has its place.
     */
    private fun applyMqttPlan(wanted: Map<MqttLink, MqttLinkPlan>): Map<MqttLink, RunningMqtt> {
        val running = mqttLinks
        val kept = HashMap<MqttLink, RunningMqtt>()
        val newIds = HashMap<MqttLink, String>()
        for ((link, linkPlan) in wanted) {
            val current = running[link]
            if (current != null && current.plan.topics == linkPlan.topics) {
                kept[link] = RunningMqtt(current.statusId, linkPlan, current.connection)
            } else {
                newIds[link] = "mqtt-${nextLinkNumber++}"
            }
        }
        for ((link, current) in running) if (link !in kept) current.connection.stop()
        graph.status.setMqttLinks(
            wanted.map { (link, linkPlan) -> LinkStatus(kept[link]?.statusId ?: newIds.getValue(link), linkPlan.isMain, linkPlan.ruleNames) }
        )
        return wanted.mapValues { (link, linkPlan) -> kept[link] ?: startMqtt(link, linkPlan, newIds.getValue(link)) }
    }

    private fun startMqtt(link: MqttLink, linkPlan: MqttLinkPlan, statusId: String): RunningMqtt {
        val connection = MqttConnection(
            context = this,
            endpoint = link.endpoint,
            topics = linkPlan.topics,
            user = link.user,
            password = link.password,
            onMessage = { topic, payload -> graph.engine.onMqttMessage(link, statusId, topic, payload) },
            onStatus = { level, text -> graph.status.setMqtt(statusId, level, text) },
        )
        connection.start()
        return RunningMqtt(statusId, linkPlan, connection)
    }

    /** Same as [applyMqttPlan] for bots: a poller restarts only when what it reads changes. */
    private fun applyBotPlan(wanted: Map<String, BotPlan>, monitoringSinceMs: Long): Map<String, RunningBot> {
        val running = bots
        val kept = HashMap<String, RunningBot>()
        val newIds = HashMap<String, String>()
        for ((token, botPlan) in wanted) {
            val current = running[token]
            val readsTheSame = current != null && current.acceptSinceMs == monitoringSinceMs &&
                current.plan.listens == botPlan.listens && current.plan.allowedChats == botPlan.allowedChats &&
                current.plan.isMain == botPlan.isMain
            if (current != null && readsTheSame) {
                kept[token] = RunningBot(current.statusId, botPlan, monitoringSinceMs, current.poller)
            } else {
                newIds[token] = "bot-${nextLinkNumber++}"
            }
        }
        for ((token, current) in running) if (token !in kept) current.poller?.stop()
        graph.status.setTelegramLinks(
            wanted.map { (token, botPlan) -> LinkStatus(kept[token]?.statusId ?: newIds.getValue(token), botPlan.isMain, botPlan.ruleNames) },
            pollingBotIds = wanted.values.filter { it.listens }.mapTo(HashSet()) { it.botId },
        )
        if (kept.values.none { it.plan.isMain && it.poller != null }) graph.status.setTelegramUnknownChat(null)
        return wanted.mapValues { (token, botPlan) ->
            kept[token] ?: run {
                val statusId = newIds.getValue(token)
                val poller = if (botPlan.listens) {
                    startPoller(token, botPlan, statusId, monitoringSinceMs)
                } else {
                    graph.status.setTelegram(statusId, StatusLevel.INFO, getString(R.string.telegram_status_send_only))
                    null
                }
                RunningBot(statusId, botPlan, monitoringSinceMs, poller)
            }
        }
    }

    private fun startPoller(token: String, botPlan: BotPlan, statusId: String, monitoringSinceMs: Long): TelegramPoller = TelegramPoller(
        context = this,
        api = TelegramApi(token),
        allowedChats = botPlan.allowedChats,
        startOffset = graph.appState.telegramOffset(botPlan.botId),
        acceptSinceMs = monitoringSinceMs,
        onOffset = { graph.appState.setTelegramOffset(botPlan.botId, it) },
        onMessage = { message -> graph.engine.onTelegramMessage(token, statusId, message) },
        // Only chats of the main bot can be allowed from the main screen; other bots' rules list theirs.
        onUnknownChat = { chat -> if (botPlan.isMain) graph.status.setTelegramUnknownChat(chat) },
        onStatus = { level, text -> graph.status.setTelegram(statusId, level, text) },
    ).also { it.start() }

    // MonitorActions: called from background threads.

    override fun ringAlarm(request: AlarmRequest) {
        mainHandler.post { ring(request) }
    }

    override fun publishMqtt(ruleName: String, link: MqttLink, topic: String, buildPayload: () -> String) {
        val connection = mqttLinks[link]?.connection
        if (connection == null) {
            graph.status.setLastAction(getString(R.string.action_mqtt_not_configured, ruleName))
            return
        }
        connection.publish(topic, buildPayload = { buildPayload().also(graph.guard::rememberSent) }) { error ->
            graph.status.setLastAction(
                if (error == null) getString(R.string.action_mqtt_sent, ruleName, topic)
                else getString(R.string.action_mqtt_failed, ruleName, error)
            )
        }
    }

    override fun sendTelegram(ruleName: String, token: String, chat: String, text: String) {
        val message = TelegramFormat.fitMessage(text)
        graph.guard.rememberSent(message)
        runOn(telegramSender) {
            val result = TelegramApi(token).sendMessage(chat, message)
            graph.status.setLastAction(
                when (result) {
                    is TelegramResult.Success -> getString(R.string.action_telegram_sent, ruleName)
                    is TelegramResult.ApiError -> getString(R.string.action_telegram_failed, ruleName, "${result.code} ${result.description}")
                    is TelegramResult.NetworkError -> getString(R.string.action_telegram_failed, ruleName, result.message)
                }
            )
        }
    }

    // The alarm: main thread only.

    private fun ring(request: AlarmRequest) {
        if (currentAlarm != null) return     // one alarm at a time
        currentAlarm = request
        player.start(request, graph.settings.current.alarm) { started ->
            mainHandler.post { onAlarmStarted(request, started) }
        }
    }

    private fun onAlarmStarted(request: AlarmRequest, started: Boolean) {
        if (currentAlarm !== request) return
        if (!started) {
            currentAlarm = null
            graph.status.setLastAction(getString(R.string.action_alarm_failed))
            stopIfIdle()
            return
        }
        graph.status.setAlarmRinging(true)
        postAlarmNotification(request)
        watchScreenOff()
    }

    private fun postAlarmNotification(request: AlarmRequest) {
        val notification = AppNotifications.alarm(this, request, player.isSilent, graph.settings.current.alarm.fullScreen)
        getSystemService(NotificationManager::class.java)?.notify(AppNotifications.ID_ALARM, notification)
    }

    private fun stopAlarm() {
        player.stop()
        onAlarmFinished()
    }

    private fun onAlarmFinished() {
        currentAlarm = null
        unwatchScreenOff()
        getSystemService(NotificationManager::class.java)?.cancel(AppNotifications.ID_ALARM)
        graph.status.setAlarmRinging(false)     // closes the alarm screen
        stopIfIdle()
    }

    private fun stopIfIdle() {
        if (currentAlarm == null && graph.settings.current.mode != Mode.MONITORING) stopSelf()
    }

    /**
     * A full-screen intent opens the alarm screen only while the phone is locked or the screen is off.
     * If the alarm started while the phone was in use, it showed as a heads-up notification; when the
     * screen then turns off, posting it again lets the system open the alarm screen.
     */
    private fun watchScreenOff() {
        if (screenOffReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val alarm = currentAlarm ?: return
                getSystemService(NotificationManager::class.java)?.cancel(AppNotifications.ID_ALARM)
                postAlarmNotification(alarm)
            }
        }
        ContextCompat.registerReceiver(this, receiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        screenOffReceiver = receiver
    }

    private fun unwatchScreenOff() {
        screenOffReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenOffReceiver = null
    }

    private fun runOn(executor: ExecutorService, task: () -> Unit) {
        try {
            executor.execute(task)
        } catch (e: RejectedExecutionException) {
            // The service is shutting down.
        }
    }

    companion object {
        /** Never change the STOP and TURN_OFF values: they are in pending intents of shown notifications. */
        const val ACTION_STOP_ALARM = "com.example.notifwatch.STOP"
        const val ACTION_TEST = "com.example.notifwatch.TEST"
        const val ACTION_RING = "com.example.notifwatch.RING"
        const val ACTION_TURN_OFF = "com.example.notifwatch.TURN_OFF"

        private const val EXTRA_RULE = "rule"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_SOUND = "sound"
        private const val EXTRA_SECONDS = "seconds"

        @Volatile private var instance: AlarmService? = null

        /** Quiet time after a settings change before connections are rebuilt (see observeSettings). */
        private const val RECONFIGURE_DELAY_MS = 400L

        /** Starts the service, or delivers a new start to it. False when Android refused the start. */
        fun start(context: Context): Boolean = startWith(context, Intent(context, AlarmService::class.java))

        fun test(context: Context): Boolean =
            startWith(context, Intent(context, AlarmService::class.java).setAction(ACTION_TEST))

        /** Stops the service; onDestroy silences a ringing alarm at once. */
        fun stop(context: Context) {
            context.stopService(Intent(context, AlarmService::class.java))
        }

        /** Stops a ringing alarm (alarm screen, notification action). Monitoring continues. */
        fun stopAlarm(context: Context) {
            val service = instance
            if (service != null) {
                service.mainHandler.post { service.stopAlarm() }
            } else {
                context.getSystemService(NotificationManager::class.java)?.cancel(AppNotifications.ID_ALARM)
            }
        }

        /**
         * Rings when the service may not be running: starts it if Android allows, otherwise posts the
         * alarm notification, whose full-screen intent opens the alarm screen, which starts the alarm.
         */
        fun ringFromBackground(context: Context, request: AlarmRequest) {
            instance?.let { service ->
                service.ringAlarm(request)
                return
            }
            if (startWith(context, ringIntent(context, request))) return
            AppNotifications.postAlarmFallback(context, request)
        }

        /** From the visible alarm screen, where starting the service is always allowed. */
        fun ringFromForeground(context: Context, request: AlarmRequest) {
            startWith(context, ringIntent(context, request))
        }

        private fun ringIntent(context: Context, request: AlarmRequest): Intent =
            Intent(context, AlarmService::class.java)
                .setAction(ACTION_RING)
                .putExtra(EXTRA_RULE, request.ruleName)
                .putExtra(EXTRA_LABEL, request.label)
                .putExtra(EXTRA_SOUND, request.soundUri)
                .putExtra(EXTRA_SECONDS, request.ruleSeconds)

        private fun Intent.toAlarmRequest(): AlarmRequest? {
            val rule = getStringExtra(EXTRA_RULE) ?: return null
            return AlarmRequest(
                ruleName = rule,
                label = getStringExtra(EXTRA_LABEL).orEmpty(),
                soundUri = getStringExtra(EXTRA_SOUND).orEmpty(),
                ruleSeconds = getIntExtra(EXTRA_SECONDS, 0).coerceAtLeast(0),
            )
        }

        private fun startWith(context: Context, intent: Intent): Boolean = try {
            ContextCompat.startForegroundService(context, intent)
            true
        } catch (e: IllegalStateException) {
            false     // ForegroundServiceStartNotAllowedException (Android 12+), from the background
        } catch (e: SecurityException) {
            false
        }

        private fun singleThread(name: String): ExecutorService =
            Executors.newSingleThreadExecutor { runnable -> Thread(runnable, name).apply { isDaemon = true } }
    }
}
