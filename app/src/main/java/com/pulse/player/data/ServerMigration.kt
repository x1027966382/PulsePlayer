package com.pulse.player.data

/** 旧明文服务器配置迁移判定（纯逻辑，可单测）。 */
object ServerMigration {
    /** 仅当加密存储无数据、旧明文有非空数据时才迁移，避免覆盖新数据。 */
    fun shouldMigrate(encryptedRaw: String?, legacyRaw: String?): Boolean =
        encryptedRaw.isNullOrBlank() && !legacyRaw.isNullOrBlank() && legacyRaw != "[]"
}
