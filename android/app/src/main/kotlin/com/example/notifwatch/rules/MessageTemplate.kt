package com.example.notifwatch.rules

/**
 * Fills placeholders in the MQTT and Telegram messages a rule sends: `{rule}` rule name, `{source}`
 * Notification / MQTT / Telegram, `{app}` app or chat name, `{title}` notification title, `{text}`
 * notification or message text. Unknown placeholders stay as written.
 */
object MessageTemplate {

    const val RULE = "rule"
    const val SOURCE = "source"
    const val APP = "app"
    const val TITLE = "title"
    const val TEXT = "text"

    fun expand(template: String, values: Map<String, String>): String {
        if ('{' !in template) return template
        val out = StringBuilder(template.length + 32)
        var i = 0
        while (i < template.length) {
            val open = template.indexOf('{', i)
            if (open < 0) {
                out.append(template, i, template.length)
                break
            }
            val close = template.indexOf('}', open + 1)
            if (close < 0) {
                out.append(template, i, template.length)
                break
            }
            out.append(template, i, open)
            val key = template.substring(open + 1, close)
            val value = values[key]
            if (value != null) out.append(value) else out.append(template, open, close + 1)
            i = close + 1
        }
        return out.toString()
    }
}
