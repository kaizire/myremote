package com.example.myremote.controller

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.myremote.core.ConnectedDevice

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
            tvDeviceIp.text = device.ipAddress
            tvDeviceType.text = device.deviceType
            tvLastActive.text = "${device.getFormattedLastActive()} • ${device.requestCount} requests"

            if (device.isBlocked) {
                tvStatusBadge.text = "BLOCKED"
                tvStatusBadge.setBackgroundColor(Color.parseColor("#FEE2E2"))
                tvStatusBadge.setTextColor(Color.parseColor("#991B1B"))
                btnBlockToggle.text = "Unblock"
                btnBlockToggle.setTextColor(Color.parseColor("#166534"))
            } else {
                tvStatusBadge.text = "ACTIVE"
                tvStatusBadge.setBackgroundColor(Color.parseColor("#DCFCE7"))
                tvStatusBadge.setTextColor(Color.parseColor("#166534"))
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
