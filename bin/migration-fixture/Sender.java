package org.exclave.migration.foreign;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Test-only sender, signed by a separate ephemeral RSA key. */
public class Sender extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getStringExtra("action");
        String target = intent.getStringExtra("target");
        if (action == null || !"com.github.miron404.exclave".equals(target)) {
            setResultCode(Activity.RESULT_CANCELED);
            return;
        }
        context.sendBroadcast(new Intent(action).setPackage(target));
        setResultCode(Activity.RESULT_OK);
    }
}
