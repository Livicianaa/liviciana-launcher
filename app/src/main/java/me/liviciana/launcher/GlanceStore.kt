package me.liviciana.launcher

import android.content.Context

class GlanceStore(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getCardOrder(): List<String> {
        val widgetIds = getWidgetIds()
        val validWidgetKeys = widgetIds.map { widgetCardId(it) }.toSet()

        val version = sp.getInt(KEY_ORDER_VERSION, 1)
        if (version < 2) {
            val migrated = DEFAULT_ORDER.toMutableList()
            for (id in widgetIds) {
                val key = widgetCardId(id)
                val addIdx = migrated.indexOf(CARD_ADD_WIDGET)
                if (addIdx >= 0) migrated.add(addIdx, key) else migrated.add(key)
            }
            sp.edit()
                .putString(KEY_CARD_ORDER, migrated.joinToString(SEP))
                .putInt(KEY_ORDER_VERSION, CURRENT_ORDER_VERSION)
                .apply()
            return migrated
        }

        val list = if (!sp.contains(KEY_CARD_ORDER)) {
            DEFAULT_ORDER.toMutableList()
        } else {
            val raw = sp.getString(KEY_CARD_ORDER, "").orEmpty()
            raw.split(SEP)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .filter { it in BUILTIN_CARDS || it == CARD_ADD_WIDGET || it in validWidgetKeys }
                .toMutableList()
        }

        list.remove(CARD_ADD_WIDGET)
        if (version < CURRENT_ORDER_VERSION && CARD_SYSTEM !in list) {
            insertSystemCard(list)
        }
        for (id in widgetIds) {
            val key = widgetCardId(id)
            if (!list.contains(key)) {
                list.add(key)
            }
        }
        list.add(CARD_ADD_WIDGET)
        if (version < CURRENT_ORDER_VERSION) {
            sp.edit()
                .putString(KEY_CARD_ORDER, list.joinToString(SEP))
                .putInt(KEY_ORDER_VERSION, CURRENT_ORDER_VERSION)
                .apply()
        }
        return list
    }

    fun setCardOrder(order: List<String>) {
        val cleaned = order.map { it.trim() }.filter { it.isNotEmpty() }.distinct().toMutableList()
        cleaned.remove(CARD_ADD_WIDGET)
        cleaned.add(CARD_ADD_WIDGET)
        sp.edit()
            .putString(KEY_CARD_ORDER, cleaned.joinToString(SEP))
            .putInt(KEY_ORDER_VERSION, CURRENT_ORDER_VERSION)
            .apply()
    }

    fun moveCard(cardId: String, delta: Int): Boolean {
        if (delta == 0 || cardId == CARD_ADD_WIDGET) return false
        val list = getCardOrder().toMutableList()
        val movableCount = list.count { it != CARD_ADD_WIDGET }
        val index = list.indexOf(cardId)
        if (index !in 0 until movableCount) return false
        val target = index + delta
        if (target !in 0 until movableCount) return false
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
        when (cardId) {
            CARD_WEATHER -> list.add(0, cardId)
            CARD_BATTERY -> {
                val storageIdx = list.indexOf(CARD_STORAGE)
                if (storageIdx >= 0) {
                    list.add(storageIdx, cardId)
                } else {
                    insertBeforeWidgets(list, cardId)
                }
            }
            CARD_STORAGE -> {
                val batteryIdx = list.indexOf(CARD_BATTERY)
                if (batteryIdx >= 0) {
                    list.add(batteryIdx + 1, cardId)
                } else {
                    insertBeforeWidgets(list, cardId)
                }
            }
            CARD_SYSTEM -> insertSystemCard(list)
            else -> insertBeforeWidgets(list, cardId)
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

    private fun insertSystemCard(list: MutableList<String>) {
        val afterHalfIdx = maxOf(list.indexOf(CARD_BATTERY), list.indexOf(CARD_STORAGE))
        if (afterHalfIdx >= 0) {
            list.add(afterHalfIdx + 1, CARD_SYSTEM)
            return
        }
        val mediaIdx = list.indexOf(CARD_MEDIA)
        if (mediaIdx >= 0) {
            list.add(mediaIdx, CARD_SYSTEM)
            return
        }
        insertBeforeWidgets(list, CARD_SYSTEM)
    }

    private fun insertBeforeWidgets(list: MutableList<String>, cardId: String) {
        val idx = list.indexOfFirst { isWidgetCard(it) || it == CARD_ADD_WIDGET }
        if (idx >= 0) list.add(idx, cardId) else list.add(cardId)
    }

    private fun saveWidgetIds(ids: List<Int>) {
        sp.edit().putString(KEY_WIDGET_IDS, ids.distinct().joinToString(SEP)).apply()
    }

    companion object {
        private const val PREFS_NAME = "glance"
        private const val KEY_CARD_ORDER = "card_order"
        private const val KEY_ORDER_VERSION = "card_order_version"
        private const val CURRENT_ORDER_VERSION = 3
        private const val KEY_WIDGET_IDS = "widget_ids"
        private const val SEP = ","

        const val CARD_WEATHER = "weather"
        const val CARD_BATTERY = "battery"
        const val CARD_STORAGE = "storage"
        const val CARD_SYSTEM = "system"
        const val CARD_MEDIA = "media"
        const val CARD_ADD_WIDGET = "add_widget"
        const val WIDGET_PREFIX = "widget:"

        val DEFAULT_ORDER = listOf(
            CARD_WEATHER,
            CARD_BATTERY,
            CARD_STORAGE,
            CARD_SYSTEM,
            CARD_MEDIA,
            CARD_ADD_WIDGET
        )

        val BUILTIN_CARDS = listOf(
            CARD_WEATHER,
            CARD_BATTERY,
            CARD_STORAGE,
            CARD_SYSTEM,
            CARD_MEDIA
        )

        fun isWidgetCard(cardId: String): Boolean = cardId.startsWith(WIDGET_PREFIX)

        fun widgetCardId(appWidgetId: Int): String = "$WIDGET_PREFIX$appWidgetId"

        fun extractWidgetId(cardId: String): Int? =
            if (isWidgetCard(cardId)) cardId.removePrefix(WIDGET_PREFIX).toIntOrNull() else null

        fun isHalfWidth(cardId: String): Boolean =
            cardId == CARD_BATTERY || cardId == CARD_STORAGE
    }
}
