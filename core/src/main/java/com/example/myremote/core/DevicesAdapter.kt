package com.example.myremote.core

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.myremote.core.R

class DevicesAdapter(
    private var devices: List<ConnectedDevice>,
    private val onBlockToggle: (ConnectedDevice) -> Unit,
    private val onDeviceClick: ((ConnectedDevice) -> Unit)? = null
) : RecyclerView.Adapter<DevicesAdapter.DeviceViewHolder>() {

    fun updateDevices(newDevices: List<ConnectedDevice>) {
        devices = newDevices
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DeviceViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_connected_device, parent, false)
        return DeviceViewHolder(view)
    }

    override fun onBindViewHolder(holder: DeviceViewHolder, position: Int) {
        holder.bind(devices[position])
    }

    override fun getItemCount(): Int = devices.size

    inner class DeviceViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvDeviceIp: TextView = itemView.findViewById(R.id.tvDeviceIp)
        private val tvDeviceType: TextView = itemView.findViewById(R.id.tvDeviceType)
        private val tvLastActive: TextView = itemView.findViewById(R.id.tvLastActive)
        private val tvStatusBadge: TextView = itemView.findViewById(R.id.tvStatusBadge)
        private val btnBlockToggle: Button = itemView.findViewById(R.id.btnBlockToggle)

        fun bind(device: ConnectedDevice) {
            val titleText = when {
                device.deviceName.isNotEmpty() && device.ipAddress.isNotEmpty() -> "${device.deviceName} (${device.ipAddress})"
                device.deviceName.isNotEmpty() -> device.deviceName
                device.ipAddress.isNotEmpty() -> device.ipAddress
                else -> device.deviceId.ifEmpty { "Host Device" }
            }
            tvDeviceIp.text = titleText

            val typeText = when {
                device.roomCode.isNotEmpty() && device.deviceType.isNotEmpty() -> "Room Code: ${device.roomCode} • ${device.deviceType}"
                device.roomCode.isNotEmpty() -> "Room Code: ${device.roomCode}"
                else -> device.deviceType.ifEmpty { "Android Host" }
            }
            tvDeviceType.text = typeText
            val batteryText = if (device.batteryPct in 1..100) {
                val chargingIcon = if (device.isCharging) "⚡" else "🔋"
                " • $chargingIcon ${device.batteryPct}%"
            } else ""
            tvLastActive.text = "${device.getFormattedLastActive()}$batteryText • ${device.requestCount} requests"

            if (device.isBlocked) {
                tvStatusBadge.text = "BLOCKED"
                tvStatusBadge.setBackgroundColor(Color.parseColor("#FEE2E2"))
                tvStatusBadge.setTextColor(Color.parseColor("#991B1B"))
                btnBlockToggle.text = "Unblock"
                btnBlockToggle.setTextColor(Color.parseColor("#166534"))
            } else {
                tvStatusBadge.text = device.status.uppercase()
                if (device.status.equals("Online", ignoreCase = true) || device.status.equals("Connected", ignoreCase = true) || device.status.equals("Active", ignoreCase = true)) {
                    tvStatusBadge.setBackgroundColor(Color.parseColor("#DCFCE7"))
                    tvStatusBadge.setTextColor(Color.parseColor("#166534"))
                } else {
                    tvStatusBadge.setBackgroundColor(Color.parseColor("#F1F5F9"))
                    tvStatusBadge.setTextColor(Color.parseColor("#64748B"))
                }
                btnBlockToggle.text = "Block"
                btnBlockToggle.setTextColor(Color.parseColor("#B91C1C"))
            }

            btnBlockToggle.setOnClickListener {
                onBlockToggle(device)
            }

            itemView.setOnClickListener {
                onDeviceClick?.invoke(device)
            }
        }
    }
}
