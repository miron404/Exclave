package io.nekohasekai.sagernet.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.database.preference.PublicDatabase
import io.nekohasekai.sagernet.database.preference.TcpKeepaliveSetting
import io.nekohasekai.sagernet.ui.BackupFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TcpKeepaliveSettingsTest {
    @Test
    fun oldInstallAndSettingsBackupRoundTrip() {
        val dao = PublicDatabase.kvPairDao
        val original = dao.all()
        val store = DataStore.configurationStore
        val backup = BackupFragment()
        try {
            for (setting in TcpKeepaliveSetting.entries) {
                store.remove(setting.key)
                assertEquals(setting.defaultSeconds, DataStore.keepaliveSeconds(setting))
                for (value in listOf("", "1.5", "invalid", "999999999999", (setting.range.first - 1).toString(), (setting.range.last + 1).toString())) {
                    assertNull(setting.parse(value))
                    store.putString(setting.key, value)
                    assertEquals(setting.defaultSeconds, DataStore.keepaliveSeconds(setting))
                }
                assertEquals(setting.range.first, setting.parse(setting.range.first.toString()))
                store.putString(setting.key, setting.range.last.toString())
            }
            val data = JsonParser.parseString(backup.doBackup(false, false, true)).asJsonObject
            TcpKeepaliveSetting.entries.forEach { store.remove(it.key) }
            backup.finishImport(data, false, false, true)
            for (setting in TcpKeepaliveSetting.entries) {
                assertEquals(setting.range.last, DataStore.keepaliveSeconds(setting))
            }
        } finally {
            dao.reset()
            dao.insert(original)
        }
    }
}
