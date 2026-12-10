package com.example.myremote.core

data class ConnectedDevice(
    val deviceId: String = "",
    val deviceName: String = "",
    val androidVersion: String = "",
    val hostVersion: String = "1.0",
    val installationDate: Long = System.currentTimeMillis(),
    var status: String = "Offline", // Online, Offline, Connected, Pending
    val ipAddress: String = "",
    val ipAddresses: List<String> = emptyList(),
    val roomCode: String = "",
    val userAgent: String = "",
    val deviceType: String = "",
    val firstConnectedTime: Long = System.currentTimeMillis(),
    var lastActiveTime: Long = System.currentTimeMillis(),
    var requestCount: Int = 1,
    var isBlocked: Boolean = false,
    val batteryPct: Int = 100,
    val isCharging: Boolean = false
) {
    fun getFormattedLastActive(): String {
        val diffSec = (System.currentTimeMillis() - lastActiveTime) / 1000
        return when {
            diffSec < 5 -> "Active just now"
            diffSec < 60 -> "Active ${diffSec}s ago"
            diffSec < 3600 -> "Active ${diffSec / 60}m ago"
            else -> "Active ${diffSec / 3600}h ago"
        }
    }
}
