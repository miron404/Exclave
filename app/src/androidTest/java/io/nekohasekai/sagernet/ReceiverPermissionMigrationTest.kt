package io.nekohasekai.sagernet

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ReceiverPermissionMigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun permissionsAndReceiverDelivery() {
        for (suffix in listOf(".SERVICE", ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")) {
            val oldName = context.packageName + suffix
            val newName = oldName + "_V2"
            val info = context.packageManager.getPermissionInfo(newName, 0)
            assertEquals(context.packageName, info.packageName)
            @Suppress("DEPRECATION")
            assertEquals(PermissionInfo.PROTECTION_SIGNATURE,
                info.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE)
            assertEquals(PackageManager.PERMISSION_GRANTED,
                ContextCompat.checkSelfPermission(context, newName))
            try {
                context.packageManager.getPermissionInfo(oldName, 0)
                throw AssertionError("Old permission still exists: " + oldName)
            } catch (_: PackageManager.NameNotFoundException) {
                // Expected on a clean installation.
            }
        }
        checkDelivery(compat = true)
        checkDelivery(compat = false)
    }

    private fun checkDelivery(compat: Boolean) {
        val action = context.packageName + if (compat) ".TEST_COMPAT" else ".TEST_SERVICE"
        val received = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == action) received.countDown()
            }
        }
        val filter = IntentFilter(action)
        if (compat) {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } else if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, context.packageName + ".SERVICE_V2",
                null, Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter, context.packageName + ".SERVICE_V2", null)
        }
        try {
            context.sendBroadcast(Intent(action).setPackage(context.packageName))
            assertTrue("In-app broadcast not received: " + action, received.await(10, TimeUnit.SECONDS))
        } finally {
            context.unregisterReceiver(receiver)
        }
    }
}
