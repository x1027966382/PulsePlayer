package com.pulse.player.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray

/**
 * 服务器配置持久化。v3.13 起用 EncryptedSharedPreferences 加密存储
 * （主密钥由 Android Keystore 托管），服务器密码不再明文落盘。
 * 旧版明文 "pulse_servers" 首次启动自动迁移后删除。
 */
class ServerStore(context: Context) {

    private val prefs: SharedPreferences = openEncrypted(context).also { encrypted ->
        migrateLegacyIfNeeded(context, encrypted)
    }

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
        const val ENCRYPTED_NAME = "pulse_servers_encrypted"
        const val LEGACY_NAME = "pulse_servers"

        fun openEncrypted(context: Context): SharedPreferences {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                ENCRYPTED_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }

        /** 旧明文迁移：加密存储为空且旧文件有数据时搬过去，随后删明文。 */
        fun migrateLegacyIfNeeded(context: Context, encrypted: SharedPreferences) {
            val legacy = context.getSharedPreferences(LEGACY_NAME, Context.MODE_PRIVATE)
            val legacyRaw = legacy.getString(KEY, null)
            if (ServerMigration.shouldMigrate(encrypted.getString(KEY, null), legacyRaw)) {
                encrypted.edit().putString(KEY, legacyRaw).apply()
            }
            if (legacyRaw != null) {
                legacy.edit().clear().apply()
            }
        }

    }
}
