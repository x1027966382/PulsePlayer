package com.pulse.player.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/**
 * 服务器配置持久化。明文存在 app 私有目录的 SharedPreferences 里，
 * 其他 App 读不到；要更稳可以换 EncryptedSharedPreferences。
 */
class ServerStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("pulse_servers", Context.MODE_PRIVATE)

    fun loadAll(): List<ServerConfig> {
        val raw = prefs.getString(KEY, "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { ServerConfig.fromJSON(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun save(config: ServerConfig) {
        val all = loadAll().toMutableList()
        val index = all.indexOfFirst { it.id == config.id }
        if (index >= 0) all[index] = config else all.add(config)
        write(all)
    }

    fun find(id: String?): ServerConfig? = loadAll().firstOrNull { it.id == id }

    fun delete(id: String) {
        write(loadAll().filterNot { it.id == id })
    }

    private fun write(list: List<ServerConfig>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJSON()) }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private companion object {
        const val KEY = "servers"
    }
}
