package io.nekohasekai.sagernet

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.core.app.ActivityScenario
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.masque.MASQUEBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.ui.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs in the actual release app process, before and after the PackageManager
 * update. Never uses the owner's signing keys or actual VPN credentials.
 */
@RunWith(AndroidJUnit4::class)
class SignatureUpgradeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val foreign = "org.exclave.migration.foreign"

    @Test
    fun seed() {
        android.util.Log.i("MigrationTest", "seed: begin")
        val group = DataStore.currentGroupId()
        android.util.Log.i("MigrationTest", "seed: group ready")
        val profile = ProxyEntity(groupId = group).apply {
            putBean(MASQUEBean().apply {
                initializeDefaultValues()
                name = "Migration MASQUE fixture"
                serverAddress = "127.0.0.1"
                serverPort = 443
                username = "fixture-user"
                password = "fixture-password"
                mtu = 1280
                http3 = true
                uriTemplate = "https://127.0.0.1/.well-known/masque/udp/{target_host}/{target_port}/"
            })
        }
        android.util.Log.i("MigrationTest", "seed: inserting MASQUE fixture")
        profile.id = SagerDatabase.proxyDao.addProxy(profile)
        android.util.Log.i("MigrationTest", "seed: fixture inserted")
        assertTrue(profile.id > 0L)
        DataStore.selectedProxy = profile.id
        DataStore.serviceMode = Key.MODE_VPN
        DataStore.bypassLan = false
        android.util.Log.i("MigrationTest", "seed: preferences saved")
        assertTrue(context.getSharedPreferences("migration-test", Context.MODE_PRIVATE)
            .edit().putLong("profile", profile.id).commit())
        android.util.Log.i("MigrationTest", "seed: complete")
    }

    @Test
    fun verifyState() {
        val id = context.getSharedPreferences("migration-test", Context.MODE_PRIVATE)
            .getLong("profile", -1)
        assertTrue("Previous app data missing", id > 0)
        assertEquals(id, DataStore.selectedProxy)
        assertEquals(Key.MODE_VPN, DataStore.serviceMode)
        assertFalse(DataStore.bypassLan)
        val profile = SagerDatabase.proxyDao.getById(id) ?: error("MASQUE profile missing")
        val bean = profile.masqueBean ?: error("MASQUE bean missing")
        assertEquals("Migration MASQUE fixture", bean.name)
        assertEquals("127.0.0.1", bean.serverAddress)
        assertEquals(443, bean.serverPort.toInt())
        assertEquals("fixture-user", bean.username)
        assertEquals("fixture-password", bean.password)
        assertEquals(1280, bean.mtu.toInt())
        assertTrue(bean.http3)
        assertEquals("https://127.0.0.1/.well-known/masque/udp/{target_host}/{target_port}/", bean.uriTemplate)
    }

    @Test
    fun foreignReceiverAndOwnBroadcast() {
        for (suffix in listOf(".SERVICE_V2", ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION_V2")) {
            assertEquals(PackageManager.PERMISSION_DENIED,
                context.packageManager.checkPermission(context.packageName + suffix, foreign))
            assertEquals(PackageManager.PERMISSION_GRANTED,
                context.packageManager.checkPermission(context.packageName + suffix, context.packageName))
        }
        // Positive control: the foreign app must actually be able to send a
        // broadcast to this package, not merely report that it tried.
        val controlAction = context.packageName + ".MIGRATION_POSITIVE_CONTROL"
        val controlLatch = CountDownLatch(1)
        val control = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == controlAction) controlLatch.countDown()
            }
        }
        ContextCompat.registerReceiver(context, control, IntentFilter(controlAction),
            ContextCompat.RECEIVER_EXPORTED)
        try {
            foreignBroadcast(controlAction)
            assertTrue("Foreign positive control was not delivered",
                controlLatch.await(10, TimeUnit.SECONDS))
        } finally {
            context.unregisterReceiver(control)
        }
        for (compat in listOf(true, false)) {
            val action = context.packageName + if (compat) ".MIGRATION_COMPAT" else ".MIGRATION_SERVICE"
            val received = CountDownLatch(1)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == action) received.countDown()
                }
            }
            val filter = IntentFilter(action)
            if (compat) {
                ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            } else if (android.os.Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, context.packageName + ".SERVICE_V2",
                    null, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter, context.packageName + ".SERVICE_V2", null)
            }
            try {
                foreignBroadcast(action)
                assertFalse("Foreign broadcast reached protected receiver", received.await(3, TimeUnit.SECONDS))
                context.sendBroadcast(Intent(action).setPackage(context.packageName))
                assertTrue("Own broadcast not delivered", received.await(10, TimeUnit.SECONDS))
            } finally {
                context.unregisterReceiver(receiver)
            }
        }
    }

    @Test
    fun vpnControlSmoke() {
        // A loopback SOCKS fixture exercises VPN startup and real control
        // broadcasts without contacting a public server. It is not a test of
        // MASQUE transport or proxy throughput.
        val profile = ProxyEntity(groupId = DataStore.currentGroupId()).apply {
            putBean(SOCKSBean().apply {
                initializeDefaultValues()
                name = "Migration VPN control fixture"
                serverAddress = "127.0.0.1"
                serverPort = 1080
            })
        }
        val originalId = DataStore.selectedProxy
        profile.id = SagerDatabase.proxyDao.addProxy(profile)
        DataStore.selectedProxy = profile.id
        val connection = SagerConnection()
        val bound = CountDownLatch(1)
        val connected = AtomicInteger()
        val state = AtomicInteger(BaseService.State.Idle.ordinal)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    check(android.net.VpnService.prepare(activity) == null) { "Test VPN consent not granted" }
                    connection.connect(activity, object : SagerConnection.Callback {
                        override fun onServiceConnected(service: ISagerNetService) {
                            state.set(service.state)
                            bound.countDown()
                        }
                        override fun stateChanged(value: BaseService.State, profileName: String?, msg: String?) {
                            state.set(value.ordinal)
                            if (value == BaseService.State.Connected) connected.incrementAndGet()
                        }
                    })
                }
                assertTrue("VPN binder not connected", bound.await(15, TimeUnit.SECONDS))
                scenario.onActivity { SagerNet.startService() }
                await("VPN startup") { state.get() == BaseService.State.Connected.ordinal }
                val before = connected.get()
                foreignBroadcast(Action.CLOSE)
                foreignBroadcast(Action.RELOAD)
                Thread.sleep(3000)
                assertEquals(BaseService.State.Connected.ordinal, state.get())
                assertEquals("Foreign reload was accepted", before, connected.get())
                SagerNet.reloadService()
                await("Own reload") { connected.get() > before && state.get() == BaseService.State.Connected.ordinal }
                SagerNet.stopService()
                await("Own stop") { state.get() == BaseService.State.Stopped.ordinal }
                scenario.onActivity { connection.disconnect(it) }
            }
        } finally {
            SagerNet.stopService()
            instrumentation.runOnMainSync { connection.disconnect(context) }
            DataStore.selectedProxy = originalId
        }
    }

    private fun foreignBroadcast(action: String) {
        val command = "am broadcast -n " + foreign + "/.Sender --es action " +
            action + " --es target " + context.packageName
        val out = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }
        assertTrue("Foreign sender did not execute: " + out, out.contains("result=-1"))
    }

    private fun await(label: String, condition: () -> Boolean) {
        val end = android.os.SystemClock.elapsedRealtime() + 30000
        while (!condition() && android.os.SystemClock.elapsedRealtime() < end) Thread.sleep(100)
        assertTrue(label + " failed", condition())
    }
}
