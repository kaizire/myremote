package com.example.myremote.core

data class ConnectedDevice(
    val ipAddress: String,
    val userAgent: String,
    val deviceType: String,
    val firstConnectedTime: Long = System.currentTimeMillis(),
    var lastActiveTime: Long = System.currentTimeMillis(),
    var requestCount: Int = 1,
    var isBlocked: Boolean = false
) {
    fun getFormattedLastActive(): String {
        val diffSec = (System.currentTimeMillis() - lastActiveTime) / 1000
        return when {
            diffSec < 5 -> "Active just now"
            diffSec < 60 -> "Active ${diffSec}s ago"
            else -> "Active ${diffSec / 60}m ago"
        }
    }
}
