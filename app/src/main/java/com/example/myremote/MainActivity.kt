package com.example.myremote

import android.Manifest
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var tabLayout: TabLayout
    private lateinit var layoutHostMode: ScrollView
    private lateinit var layoutControllerMode: View
    private lateinit var layoutAdminMode: View

    // Host Mode Views
    private lateinit var tvServerStatus: TextView
    private lateinit var tvServerUrl: TextView
    private lateinit var btnToggleServer: Button
    private lateinit var btnEnableAccessibility: Button
    private lateinit var btnEnableDeviceAdmin: Button

    // Controller Mode Views
    private lateinit var etTargetIp: EditText
    private lateinit var btnConnect: Button
    private lateinit var webViewRemote: WebView
    private lateinit var btnCtrlScreenOff: Button
    private lateinit var btnCtrlScreenOn: Button
    private lateinit var btnCtrlPowerMenu: Button
    private lateinit var btnCtrlBack: Button
    private lateinit var btnCtrlHome: Button
    private lateinit var btnCtrlRecents: Button

    // Admin Mode Views
    private lateinit var tvAdminDeviceCount: TextView
    private lateinit var btnRefreshDevices: Button
    private lateinit var rvConnectedDevices: RecyclerView
    private lateinit var tvNoDevices: TextView
    private lateinit var devicesAdapter: DevicesAdapter

    private val threadPool = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private val refreshAdminRunnable = object : Runnable {
        override fun run() {
            if (layoutAdminMode.visibility == View.VISIBLE) {
                updateAdminUi()
                handler.postDelayed(this, 2000)
            }
        }
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, RemoteScreenService::class.java).apply {
                putExtra(RemoteScreenService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(RemoteScreenService.EXTRA_RESULT_DATA, result.data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            handler.postDelayed({ updateHostUi() }, 1000)
        } else {
            Toast.makeText(this, "Screen capture permission denied", Toast.LENGTH_SHORT).show()
        }
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            requestScreenCapture()
        } else {
            Toast.makeText(this, "Notification permission required for background service", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initViews()
        setupTabs()
        setupHostListeners()
        setupControllerListeners()
        setupAdminListeners()
    }

    override fun onResume() {
        super.onResume()
        updateHostUi()
        if (layoutAdminMode.visibility == View.VISIBLE) {
            updateAdminUi()
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshAdminRunnable)
    }

    private fun initViews() {
        tabLayout = findViewById(R.id.tabLayout)
        layoutHostMode = findViewById(R.id.layoutHostMode)
        layoutControllerMode = findViewById(R.id.layoutControllerMode)
        layoutAdminMode = findViewById(R.id.layoutAdminMode)

        tvServerStatus = findViewById(R.id.tvServerStatus)
        tvServerUrl = findViewById(R.id.tvServerUrl)
        btnToggleServer = findViewById(R.id.btnToggleServer)
        btnEnableAccessibility = findViewById(R.id.btnEnableAccessibility)
        btnEnableDeviceAdmin = findViewById(R.id.btnEnableDeviceAdmin)

        etTargetIp = findViewById(R.id.etTargetIp)
        btnConnect = findViewById(R.id.btnConnect)
        webViewRemote = findViewById(R.id.webViewRemote)
        btnCtrlScreenOff = findViewById(R.id.btnCtrlScreenOff)
        btnCtrlScreenOn = findViewById(R.id.btnCtrlScreenOn)
        btnCtrlPowerMenu = findViewById(R.id.btnCtrlPowerMenu)
        btnCtrlBack = findViewById(R.id.btnCtrlBack)
        btnCtrlHome = findViewById(R.id.btnCtrlHome)
        btnCtrlRecents = findViewById(R.id.btnCtrlRecents)

        tvAdminDeviceCount = findViewById(R.id.tvAdminDeviceCount)
        btnRefreshDevices = findViewById(R.id.btnRefreshDevices)
        rvConnectedDevices = findViewById(R.id.rvConnectedDevices)
        tvNoDevices = findViewById(R.id.tvNoDevices)

        // Setup Admin RecyclerView
        devicesAdapter = DevicesAdapter(emptyList()) { device ->
            RemoteHttpServer.instance?.setDeviceBlocked(device.ipAddress, !device.isBlocked)
            updateAdminUi()
        }
        rvConnectedDevices.layoutManager = LinearLayoutManager(this)
        rvConnectedDevices.adapter = devicesAdapter

        // Setup WebView
        webViewRemote.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        webViewRemote.webViewClient = WebViewClient()
    }

    private fun setupTabs() {
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                handler.removeCallbacks(refreshAdminRunnable)
                when (tab?.position) {
                    0 -> {
                        layoutHostMode.visibility = View.VISIBLE
                        layoutControllerMode.visibility = View.GONE
                        layoutAdminMode.visibility = View.GONE
                        updateHostUi()
                    }
                    1 -> {
                        layoutHostMode.visibility = View.GONE
                        layoutControllerMode.visibility = View.VISIBLE
                        layoutAdminMode.visibility = View.GONE
                    }
                    2 -> {
                        layoutHostMode.visibility = View.GONE
                        layoutControllerMode.visibility = View.GONE
                        layoutAdminMode.visibility = View.VISIBLE
                        updateAdminUi()
                        handler.post(refreshAdminRunnable)
                    }
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })
    }

    private fun setupHostListeners() {
        btnToggleServer.setOnClickListener {
            if (RemoteScreenService.isServiceRunning) {
                val intent = Intent(this, RemoteScreenService::class.java).apply {
                    action = RemoteScreenService.ACTION_STOP
                }
                startService(intent)
                handler.postDelayed({ updateHostUi() }, 500)
            } else {
                checkPermissionsAndStart()
            }
        }

        btnEnableAccessibility.setOnClickListener {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            startActivity(intent)
        }

        btnEnableDeviceAdmin.setOnClickListener {
            val compName = ComponentName(this, RemoteDeviceAdminReceiver::class.java)
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, compName)
                putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Required to turn screen off / lock device remotely.")
            }
            startActivity(intent)
        }
    }

    private fun setupAdminListeners() {
        btnRefreshDevices.setOnClickListener {
            updateAdminUi()
        }
    }

    private fun updateAdminUi() {
        val server = RemoteHttpServer.instance
        if (server == null || !RemoteScreenService.isServiceRunning) {
            tvAdminDeviceCount.text = "Server is offline"
            devicesAdapter.updateDevices(emptyList())
            rvConnectedDevices.visibility = View.GONE
            tvNoDevices.visibility = View.VISIBLE
            tvNoDevices.text = "Start Remote Server to view connected devices"
            return
        }

        val devices = server.getConnectedDevices()
        tvAdminDeviceCount.text = "${devices.size} Active Connected Devices"

        if (devices.isEmpty()) {
            rvConnectedDevices.visibility = View.GONE
            tvNoDevices.visibility = View.VISIBLE
            tvNoDevices.text = getString(R.string.no_devices)
        } else {
            rvConnectedDevices.visibility = View.VISIBLE
            tvNoDevices.visibility = View.GONE
            devicesAdapter.updateDevices(devices)
        }
    }

    private fun formatUrl(input: String): String {
        var urlStr = input.trim()
        if (urlStr.isEmpty()) return ""
        if (!urlStr.startsWith("http://") && !urlStr.startsWith("https://")) {
            urlStr = "http://$urlStr"
        }
        val uriWithoutScheme = urlStr.substringAfter("://")
        val hostPort = uriWithoutScheme.substringBefore("/")
        if (!hostPort.contains(":")) {
            val pathPart = if (uriWithoutScheme.contains("/")) "/" + uriWithoutScheme.substringAfter("/") else ""
            urlStr = "${urlStr.substringBefore("://")}://$hostPort:8080$pathPart"
        }
        return urlStr
    }

    private fun setupControllerListeners() {
        btnConnect.setOnClickListener {
            val rawInput = etTargetIp.text.toString().trim()
            if (rawInput.isEmpty()) {
                Toast.makeText(this, "Please enter target IP address", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val formattedUrl = formatUrl(rawInput)
            webViewRemote.loadUrl(formattedUrl)
        }

        btnCtrlScreenOff.setOnClickListener { sendRemoteCommand("screen_off") }
        btnCtrlScreenOn.setOnClickListener { sendRemoteCommand("screen_on") }
        btnCtrlPowerMenu.setOnClickListener { sendRemoteCommand("power_menu") }
        btnCtrlBack.setOnClickListener { sendRemoteCommand("back") }
        btnCtrlHome.setOnClickListener { sendRemoteCommand("home") }
        btnCtrlRecents.setOnClickListener { sendRemoteCommand("recents") }
    }

    private fun checkPermissionsAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        requestScreenCapture()
    }

    private fun requestScreenCapture() {
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(mpManager.createScreenCaptureIntent())
    }

    private fun updateHostUi() {
        val isRunning = RemoteScreenService.isServiceRunning
        val ipAddress = NetworkUtils.getIpAddress(this)

        if (isRunning) {
            tvServerStatus.text = getString(R.string.server_running)
            tvServerStatus.setTextColor(ContextCompat.getColor(this, R.color.status_running))
            tvServerUrl.text = "http://$ipAddress:8080"
            btnToggleServer.text = getString(R.string.stop_server)
            btnToggleServer.setBackgroundColor(ContextCompat.getColor(this, R.color.status_stopped))
        } else {
            tvServerStatus.text = getString(R.string.server_stopped)
            tvServerStatus.setTextColor(ContextCompat.getColor(this, R.color.status_stopped))
            tvServerUrl.text = "http://$ipAddress:8080 (Stopped)"
            btnToggleServer.text = getString(R.string.start_server)
            btnToggleServer.setBackgroundColor(ContextCompat.getColor(this, R.color.md_theme_primary))
        }

        // Accessibility Status
        if (RemoteAccessibilityService.isEnabled()) {
            btnEnableAccessibility.text = getString(R.string.permission_granted)
            btnEnableAccessibility.isEnabled = false
        } else {
            btnEnableAccessibility.text = getString(R.string.grant_permission)
            btnEnableAccessibility.isEnabled = true
        }

        // Device Admin Status
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val compName = ComponentName(this, RemoteDeviceAdminReceiver::class.java)
        if (dpm.isAdminActive(compName)) {
            btnEnableDeviceAdmin.text = getString(R.string.permission_granted)
            btnEnableDeviceAdmin.isEnabled = false
        } else {
            btnEnableDeviceAdmin.text = getString(R.string.grant_permission)
            btnEnableDeviceAdmin.isEnabled = true
        }
    }

    private fun sendRemoteCommand(cmd: String) {
        val rawInput = etTargetIp.text.toString().trim()
        if (rawInput.isEmpty()) {
            Toast.makeText(this, "Enter target IP first", Toast.LENGTH_SHORT).show()
            return
        }
        var baseUrl = formatUrl(rawInput)
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length - 1)
        }

        val commandUrl = "$baseUrl/api/command?cmd=$cmd"

        threadPool.execute {
            try {
                val url = URL(commandUrl)
                val connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 3000
                connection.readTimeout = 3000

                val responseCode = connection.responseCode
                if (responseCode == 200) {
                    val responseText = connection.inputStream.bufferedReader().readText()
                    handler.post {
                        Toast.makeText(this@MainActivity, "Command executed: $cmd", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    handler.post {
                        Toast.makeText(this@MainActivity, "HTTP Error: $responseCode", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                handler.post {
                    Toast.makeText(this@MainActivity, "Failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
