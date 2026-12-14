package com.example.notifwatch.mqtt

/**
 * MQTT 3.1.1 topic rules (OASIS standard, section 4.7): levels are separated by "/", "+" stands for
 * exactly one level and "#" for any number of levels at the end.
 */
object MqttTopic {

    /** Longest topic the app accepts (the protocol allows 65535 bytes; real topics are short). */
    const val MAX_LENGTH = 200

    /**
     * True when [filter] is a topic one may subscribe to: not empty, "#" only as the whole last
     * level, "+" only as a whole level.
     */
    fun isValidFilter(filter: String): Boolean {
        if (filter.isEmpty() || filter.length > MAX_LENGTH) return false
        val levels = filter.split('/')
        return levels.withIndex().all { (index, level) ->
            when {
                level == "#" -> index == levels.lastIndex
                level == "+" -> true
                else -> '#' !in level && '+' !in level
            }
        }
    }

    /** True when a message published on [topic] reaches a subscription to [filter]. */
    fun matches(filter: String, topic: String): Boolean {
        if (filter == topic) return true
        // Topics starting with $ (broker statistics) are never matched by a leading wildcard.
        if (topic.startsWith('$') && (filter.startsWith('+') || filter.startsWith('#'))) return false
        val filterLevels = filter.split('/')
        val topicLevels = topic.split('/')
        for ((index, level) in filterLevels.withIndex()) {
            // "sport/#" also matches "sport" itself.
            if (level == "#") return index == filterLevels.lastIndex
            if (index >= topicLevels.size) return false
            if (level != "+" && level != topicLevels[index]) return false
        }
        return topicLevels.size == filterLevels.size
    }
}
