package com.example.myremote.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import java.net.NetworkInterface
import java.util.Collections

object NetworkUtils {
    private const val TAG = "NetworkUtils"

    fun getIpAddresses(context: Context? = null): List<String> {
        val addresses = mutableListOf<String>()
        try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (intf in interfaces) {
                if (intf.isLoopback || !intf.isUp) continue
                val addrs = Collections.list(intf.inetAddresses)
                for (addr in addrs) {
                    if (!addr.isLoopbackAddress && addr is java.net.Inet4Address) {
                        val hostAddress = addr.hostAddress
                        if (!hostAddress.isNull_or_empty() && hostAddress != "127.0.0.1") {
                            addresses.add(hostAddress)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting IP addresses", e)
        }
        return addresses.distinct()
    }

    fun getIpAddress(context: Context): String {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return getFallbackIp()
            val caps = cm.getNetworkCapabilities(network) ?: return getFallbackIp()

            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                return getFallbackIp()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking connectivity", e)
        }
        return getFallbackIp()
    }

    private fun getFallbackIp(): String {
        val ips = getIpAddresses()
        return ips.firstOrNull() ?: "127.0.0.1"
    }

    private fun String?.isNull_or_empty(): Boolean = this == null || this.isEmpty()
}
