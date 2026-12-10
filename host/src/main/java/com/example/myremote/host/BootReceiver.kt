package com.example.myremote.host

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.myremote.core.FirebaseRemoteManager

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.d("BootReceiver", "Boot event received: $action")

        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            try {
                FirebaseRemoteManager.init(context)
                FirebaseRemoteManager.signInAnonymously { _, _ -> }
                val roomCode = FirebaseRemoteManager.getOrCreateRoomCode(context)
                FirebaseRemoteManager.registerHostDevice(context, "Online", roomCode)

                FirebaseRemoteManager.listenForConnectionRequests(context) { _, controllerId ->
                    Log.d("BootReceiver", "Connection request received on boot from $controllerId")
                }
            } catch (e: Exception) {
                Log.e("BootReceiver", "Error handling boot event", e)
            }
        }
    }
}
