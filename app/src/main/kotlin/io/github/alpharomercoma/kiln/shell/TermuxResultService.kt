package io.github.alpharomercoma.kiln.shell

import android.app.Service
import android.content.Intent
import android.os.IBinder

/** Receives what Termux hands back through the PendingIntent a run_command sent. */
class TermuxResultService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.data?.lastPathSegment?.toIntOrNull()
        val bundle = intent?.getBundleExtra(TermuxContract.RESULT_BUNDLE)
        if (code != null) TermuxRelay.complete(code, bundle)
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
