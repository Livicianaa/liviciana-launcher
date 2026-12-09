package me.liviciana.launcher

import android.content.Context
import java.time.LocalDate
import java.time.temporal.ChronoUnit

class GlanceStore(context: Context) {

    data class CountdownTarget(
        val year: Int,
        val month: Int,
        val day: Int,
        val label: String
    )

    private val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getCardOrder(): List<String> {
        val widgetIds = getWidgetIds()
        val list = if (!sp.contains(KEY_CARD_ORDER)) {
            DEFAULT_ORDER.toMutableList()
        } else {
            val raw = sp.getString(KEY_CARD_ORDER, "").orEmpty()
            raw.split(SEP)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toMutableList()
        }

        if (!list.contains(CARD_ADD_WIDGET)) {
            val mediaIdx = list.indexOf(CARD_MEDIA)
            if (mediaIdx >= 0) list.add(mediaIdx, CARD_ADD_WIDGET) else list.add(CARD_ADD_WIDGET)
        }

        val validWidgetKeys = widgetIds.map { widgetCardId(it) }.toSet()
        list.removeAll { isWidgetCard(it) && it !in validWidgetKeys }
        for (id in widgetIds) {
            val key = widgetCardId(id)
            if (!list.contains(key)) {
                val addIdx = list.indexOf(CARD_ADD_WIDGET)
                if (addIdx >= 0) list.add(addIdx, key) else list.add(key)
            }
        }
        return list
    }

    fun setCardOrder(order: List<String>) {
        val cleaned = order.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        sp.edit().putString(KEY_CARD_ORDER, cleaned.joinToString(SEP)).apply()
    }

    fun moveCard(cardId: String, delta: Int): Boolean {
        if (delta == 0) return false
        val list = getCardOrder().toMutableList()
        val index = list.indexOf(cardId)
        if (index < 0) return false
        val target = index + delta
        if (target !in list.indices) return false
        val item = list.removeAt(index)
        list.add(target, item)
        setCardOrder(list)
        return true
    }

    fun removeCard(cardId: String) {
        if (cardId == CARD_ADD_WIDGET) return
        val list = getCardOrder().toMutableList()
        list.remove(cardId)
        setCardOrder(list)
        if (isWidgetCard(cardId)) {
            extractWidgetId(cardId)?.let { id ->
                val ids = getWidgetIds().toMutableList()
                ids.remove(id)
                saveWidgetIds(ids)
            }
        }
    }

    fun restoreCard(cardId: String) {
        if (cardId !in BUILTIN_CARDS) return
        val list = getCardOrder().toMutableList()
        if (list.contains(cardId)) return
        if (cardId == CARD_MEDIA) {
            list.add(cardId)
        } else {
            val addIdx = list.indexOf(CARD_ADD_WIDGET)
            if (addIdx >= 0) list.add(addIdx, cardId) else list.add(cardId)
        }
        setCardOrder(list)
    }

    fun getHiddenBuiltinCards(): List<String> {
        val active = getCardOrder().toSet()
        return BUILTIN_CARDS.filter { it !in active }
    }

    fun getWidgetIds(): List<Int> {
        val raw = sp.getString(KEY_WIDGET_IDS, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split(SEP)
            .mapNotNull { it.trim().toIntOrNull() }
            .distinct()
    }

    fun addWidgetId(appWidgetId: Int) {
        val ids = getWidgetIds().toMutableList()
        if (!ids.contains(appWidgetId)) {
            ids.add(appWidgetId)
            saveWidgetIds(ids)
        }
        val order = getCardOrder().toMutableList()
        val key = widgetCardId(appWidgetId)
        if (!order.contains(key)) {
            val addIdx = order.indexOf(CARD_ADD_WIDGET)
            if (addIdx >= 0) order.add(addIdx, key) else order.add(key)
            setCardOrder(order)
        }
    }

    fun removeWidgetId(appWidgetId: Int) {
        val ids = getWidgetIds().toMutableList()
        if (ids.remove(appWidgetId)) {
            saveWidgetIds(ids)
        }
        val order = getCardOrder().toMutableList()
        if (order.remove(widgetCardId(appWidgetId))) {
            setCardOrder(order)
        }
    }

    fun getCountdownTarget(): CountdownTarget {
        if (sp.contains(KEY_COUNTDOWN_YEAR)) {
            val year = sp.getInt(KEY_COUNTDOWN_YEAR, -1)
            val month = sp.getInt(KEY_COUNTDOWN_MONTH, 1)
            val day = sp.getInt(KEY_COUNTDOWN_DAY, 1)
            val label = sp.getString(KEY_COUNTDOWN_LABEL, DEFAULT_COUNTDOWN_LABEL)
                ?.takeIf { it.isNotBlank() } ?: DEFAULT_COUNTDOWN_LABEL
            if (year > 0) {
                try {
                    LocalDate.of(year, month, day)
                    return CountdownTarget(year, month, day, label)
                } catch (_: Exception) {
                }
            }
        }
        return defaultCountdownTarget()
    }

    fun setCountdownTarget(year: Int, month: Int, day: Int, label: String) {
        val cleanLabel = label.trim().ifEmpty { DEFAULT_COUNTDOWN_LABEL }
        sp.edit()
            .putInt(KEY_COUNTDOWN_YEAR, year)
            .putInt(KEY_COUNTDOWN_MONTH, month)
            .putInt(KEY_COUNTDOWN_DAY, day)
            .putString(KEY_COUNTDOWN_LABEL, cleanLabel)
            .apply()
    }

    fun resetCountdownTarget() {
        sp.edit()
            .remove(KEY_COUNTDOWN_YEAR)
            .remove(KEY_COUNTDOWN_MONTH)
            .remove(KEY_COUNTDOWN_DAY)
            .remove(KEY_COUNTDOWN_LABEL)
            .apply()
    }

    fun getDaysRemaining(target: CountdownTarget = getCountdownTarget()): Long {
        val today = LocalDate.now()
        return try {
            val date = LocalDate.of(target.year, target.month, target.day)
            ChronoUnit.DAYS.between(today, date)
        } catch (_: Exception) {
            0L
        }
    }

    private fun defaultCountdownTarget(): CountdownTarget {
        val today = LocalDate.now()
        val year = if (today.monthValue == 1 && today.dayOfMonth == 1) today.year else today.year + 1
        return CountdownTarget(year, 1, 1, DEFAULT_COUNTDOWN_LABEL)
    }

    private fun saveWidgetIds(ids: List<Int>) {
        sp.edit().putString(KEY_WIDGET_IDS, ids.distinct().joinToString(SEP)).apply()
    }

    companion object {
        private const val PREFS_NAME = "glance"
        private const val KEY_CARD_ORDER = "card_order"
        private const val KEY_WIDGET_IDS = "widget_ids"
        private const val KEY_COUNTDOWN_YEAR = "countdown_year"
        private const val KEY_COUNTDOWN_MONTH = "countdown_month"
        private const val KEY_COUNTDOWN_DAY = "countdown_day"
        private const val KEY_COUNTDOWN_LABEL = "countdown_label"
        private const val DEFAULT_COUNTDOWN_LABEL = "Yılbaşı"
        private const val SEP = ","

        const val CARD_DATE = "date"
        const val CARD_BATTERY = "battery"
        const val CARD_WEATHER = "weather"
        const val CARD_COUNTDOWN = "countdown"
        const val CARD_STORAGE = "storage"
        const val CARD_ADD_WIDGET = "add_widget"
        const val CARD_MEDIA = "media"
        const val WIDGET_PREFIX = "widget:"

        val DEFAULT_ORDER = listOf(
            CARD_DATE,
            CARD_BATTERY,
            CARD_WEATHER,
            CARD_COUNTDOWN,
            CARD_STORAGE,
            CARD_ADD_WIDGET,
            CARD_MEDIA
        )

        val BUILTIN_CARDS = listOf(
            CARD_DATE,
            CARD_BATTERY,
            CARD_WEATHER,
            CARD_COUNTDOWN,
            CARD_STORAGE,
            CARD_MEDIA
        )

        fun isWidgetCard(cardId: String): Boolean = cardId.startsWith(WIDGET_PREFIX)

        fun widgetCardId(appWidgetId: Int): String = "$WIDGET_PREFIX$appWidgetId"

        fun extractWidgetId(cardId: String): Int? =
            if (isWidgetCard(cardId)) cardId.removePrefix(WIDGET_PREFIX).toIntOrNull() else null

        fun isHalfWidth(cardId: String): Boolean =
            cardId == CARD_DATE || cardId == CARD_BATTERY || cardId == CARD_COUNTDOWN || cardId == CARD_STORAGE
    }
}
