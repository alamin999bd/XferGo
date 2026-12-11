package com.xfergo.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class TransferHistoryItem(
    val id: String,
    val direction: String,
    val fileName: String,
    val size: Long,
    val timestamp: Long,
    val status: String
)

object TransferHistoryStore {
    private const val PREFS = "xfergo_transfer_history"
    private const val KEY_ITEMS = "items"
    private const val MAX_ITEMS = 200

    @Synchronized
    fun add(context: Context, direction: String, fileName: String, size: Long, status: String) {
        val items = read(context).toMutableList()
        items.add(0, TransferHistoryItem(UUID.randomUUID().toString(), direction,
            fileName.take(240), size.coerceAtLeast(0L), System.currentTimeMillis(), status))
        val array = JSONArray()
        items.take(MAX_ITEMS).forEach { item ->
            array.put(JSONObject().apply {
                put("id", item.id)
                put("direction", item.direction)
                put("fileName", item.fileName)
                put("size", item.size)
                put("timestamp", item.timestamp)
                put("status", item.status)
            })
        }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_ITEMS, array.toString()).apply()
    }

    @Synchronized
    fun read(context: Context): List<TransferHistoryItem> {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ITEMS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                TransferHistoryItem(
                    id = obj.optString("id", UUID.randomUUID().toString()),
                    direction = obj.optString("direction", "Transfer"),
                    fileName = obj.optString("fileName", "Unknown file"),
                    size = obj.optLong("size", 0L),
                    timestamp = obj.optLong("timestamp", 0L),
                    status = obj.optString("status", "Unknown")
                )
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_ITEMS).apply()
    }
}
