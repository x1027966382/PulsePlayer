package com.pulse.player.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 旧明文服务器配置迁移判定（纯逻辑）。 */
class ServerStoreMigrationTest {

    private fun shouldMigrate(e: String?, l: String?) = ServerMigration.shouldMigrate(e, l)

    @Test fun migratesWhenEncryptedEmptyAndLegacyHasData() {
        assertTrue(shouldMigrate(null, "[{\"id\":\"1\"}]"))
        assertTrue(shouldMigrate("", "[{\"id\":\"1\"}]"))
    }

    @Test fun doesNotOverwriteEncryptedData() {
        assertFalse(shouldMigrate("[{\"id\":\"2\"}]", "[{\"id\":\"1\"}]"))
    }

    @Test fun doesNotMigrateEmptyLegacy() {
        assertFalse(shouldMigrate(null, null))
        assertFalse(shouldMigrate(null, ""))
        assertFalse(shouldMigrate(null, "[]"))
    }
}
