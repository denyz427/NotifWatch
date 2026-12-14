package com.example.notifwatch.rules

/**
 * The rule list compiled for fast matching. Built once whenever the rules change; matching an event
 * then does no parsing and no regex compilation. Order is priority: the first rule in the list that
 * matches wins. Cost per event: O(rules x keywords x text length).
 */
class RuleMatcher(rules: List<Rule>) {

    private class CompiledRule(
        val rule: Rule,
        private val keywords: KeywordNode,
        private val exclusions: List<KeywordNode>,
        val apps: Set<String>,
    ) {
        fun matches(textLower: String): Boolean =
            keywords.matches(textLower) && exclusions.none { it.matches(textLower) }
    }

    private val notificationRules: List<CompiledRule>
    private val telegramRules: List<CompiledRule>

    /** Enabled rules that react to MQTT commands, in priority order. */
    val mqttRules: List<Rule>

    init {
        val active = rules.filter { it.enabled }
        val compiled = active
            .filter { it.keywordExpression.isNotBlank() && (it.watchNotifications || it.watchTelegram) }
            .map { rule ->
                CompiledRule(
                    rule = rule,
                    keywords = KeywordExpression.compile(rule.keywordExpression, rule.wholeWord),
                    exclusions = rule.exclusions.map { KeywordExpression.term(it, rule.wholeWord) },
                    apps = rule.appPackages.toHashSet(),
                )
            }
        notificationRules = compiled.filter { it.rule.watchNotifications }
        telegramRules = compiled.filter { it.rule.watchTelegram }
        mqttRules = active.filter { it.watchMqtt && it.mqttCommand.isNotBlank() }
    }

    /** [textLower] must be the notification's title and text, lower-cased with [String.lowercase]. */
    fun matchNotification(packageName: String, textLower: String): Rule? =
        notificationRules.firstOrNull { (it.apps.isEmpty() || packageName in it.apps) && it.matches(textLower) }?.rule

    /**
     * The first rule that reacts to Telegram, [accepts] the message (its bot and chat), and whose
     * keywords match. [textLower] must be the message text, lower-cased with [String.lowercase].
     */
    fun matchTelegram(textLower: String, accepts: (Rule) -> Boolean): Rule? =
        telegramRules.firstOrNull { accepts(it.rule) && it.matches(textLower) }?.rule
}
