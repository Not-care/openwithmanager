package io.github.openwithmonitor.provider;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;

/** Receives a fallback payload when a resolver cannot call the exported provider. */
public final class CaptureReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        if (Build.VERSION.SDK_INT < 34) {
            return;
        }
        int sentFromUid = getSentFromUid();
        if (!CaptureProvider.isTrustedUid(context, sentFromUid)) {
            CaptureProvider.rejectedFromReceiver(context, sentFromUid, intent.getAction());
            return;
        }
        Bundle payload = intent.getBundleExtra(CaptureProvider.EXTRA_CAPTURE_PAYLOAD);
        if (payload == null) {
            return;
        }
        if (CaptureProvider.ACTION_CAPTURE.equals(intent.getAction())) {
            CaptureProvider.recordFromReceiver(context, payload);
        } else if (CaptureProvider.ACTION_PING.equals(intent.getAction())) {
            CaptureProvider.pingFromReceiver(context, payload);
        } else if (CaptureProvider.ACTION_ERROR.equals(intent.getAction())) {
            CaptureProvider.errorFromReceiver(context, payload);
        }
    }
}
