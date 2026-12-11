package com.example.myremote.controller

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricPrompt
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.myremote.core.ConnectedDevice
import com.example.myremote.core.DevicesAdapter
import com.example.myremote.core.FirebaseRemoteManager
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class ControllerActivity : AppCompatActivity() {

    private lateinit var etTargetIp: EditText
    private lateinit var btnConnect: Button
    private lateinit var webViewRemote: WebView
    private lateinit var imageViewRemote: ImageView
    private lateinit var webViewMap: WebView
    private lateinit var tvLocationCoordinates: TextView
    private val pendingRemoteBitmap = AtomicReference<Bitmap?>(null)
    private val remoteDrawPosted = AtomicBoolean(false)
    private lateinit var btnCtrlScreenOff: Button
    private lateinit var btnCtrlScreenOn: Button
    private lateinit var btnCtrlPowerMenu: Button
    private lateinit var btnCtrlBack: Button
    private lateinit var btnCtrlHome: Button
    private lateinit var btnCtrlRecents: Button
    private lateinit var btnCtrlBlur: Button
    private lateinit var btnCtrlFlashlightOn: Button
    private lateinit var btnCtrlFlashlightOff: Button
    private lateinit var btnCtrlVibrate: Button
    private lateinit var btnCtrlVolUp: Button
    private lateinit var btnCtrlVolDown: Button

    private lateinit var tvTotalHosts: TextView
    private lateinit var tvOnlineHosts: TextView
    private lateinit var tvOfflineHosts: TextView
    private lateinit var tvActiveConnections: TextView
    private lateinit var etSearchHost: EditText

    private lateinit var tvAdminDeviceCount: TextView
    private lateinit var btnRefreshDevices: Button
    private lateinit var rvConnectedDevices: RecyclerView
    private lateinit var tvNoDevices: TextView
    private lateinit var devicesAdapter: DevicesAdapter
    private var allRegisteredHosts: List<ConnectedDevice> = emptyList()

    private val threadPool = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private val refreshConnectedDevicesRunnable = object : Runnable {
        override fun run() {
            updateConnectedDevicesUi()
            handler.postDelayed(this, 2000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_controller)

        FirebaseRemoteManager.init(this)
        setSupportActionBar(findViewById(R.id.toolbar))

        if (FirebaseRemoteManager.getCurrentUser() == null) {
            showAdminLoginDialog()
        } else {
            checkBiometricAuth()
        }

        initViews()
        setupControllerListeners()
        setupDevicesListeners()
        setupImageViewTouchListener()
        startControllerGpsTracking()

        FirebaseRemoteManager.listenToRegisteredHosts { hosts ->
            handler.post { updateDashboardAndDevices(hosts) }
        }
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_controller, menu)
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_admin_login -> {
                showAdminLoginDialog()
                return true
            }
            R.id.action_active_devices -> {
                showActiveDevicesDialog()
                return true
            }
            R.id.action_favorites -> {
                showFavoritesDialog()
                return true
            }
            R.id.action_toggle_theme -> {
                toggleAppTheme()
                return true
            }
            R.id.action_fullscreen -> {
                showFullscreenStreamDialog()
                return true
            }
            R.id.action_play_siren -> {
                sendRemoteCommand("play_siren")
                Toast.makeText(this, "Ringing siren on target device...", Toast.LENGTH_SHORT).show()
                return true
            }
            R.id.action_camera_front -> {
                sendRemoteCommand("camera_front")
                Toast.makeText(this, "Streaming Front Camera...", Toast.LENGTH_SHORT).show()
                return true
            }
            R.id.action_camera_back -> {
                sendRemoteCommand("camera_back")
                Toast.makeText(this, "Streaming Back Camera...", Toast.LENGTH_SHORT).show()
                return true
            }
            R.id.action_camera_off -> {
                sendRemoteCommand("camera_off")
                Toast.makeText(this, "Stopping Camera Stream...", Toast.LENGTH_SHORT).show()
                return true
            }
            R.id.action_flashlight_on -> {
                sendRemoteCommand("flashlight_on")
                Toast.makeText(this, "Turning torch ON...", Toast.LENGTH_SHORT).show()
                return true
            }
            R.id.action_flashlight_off -> {
                sendRemoteCommand("flashlight_off")
                Toast.makeText(this, "Turning torch OFF...", Toast.LENGTH_SHORT).show()
                return true
            }
            R.id.action_vibrate -> {
                sendRemoteCommand("vibrate")
                Toast.makeText(this, "Triggering vibration...", Toast.LENGTH_SHORT).show()
                return true
            }
            R.id.action_wifi_toggle -> {
                sendRemoteCommand("wifi_settings")
                Toast.makeText(this, "Opening Wi-Fi settings...", Toast.LENGTH_SHORT).show()
                return true
            }
            R.id.action_bluetooth_toggle -> {
                sendRemoteCommand("bluetooth_settings")
                Toast.makeText(this, "Opening Bluetooth settings...", Toast.LENGTH_SHORT).show()
                return true
            }
            R.id.action_refresh_devices -> {
                updateConnectedDevicesUi()
                Toast.makeText(this, "Refreshing devices...", Toast.LENGTH_SHORT).show()
                return true
            }
            R.id.action_about -> {
                AlertDialog.Builder(this)
                    .setTitle("About My Remote Controller")
                    .setMessage("My Remote Controller v1.0\nSecurely control and manage remote Android host devices via Firebase & LAN.")
                    .setPositiveButton("OK", null)
                    .show()
                return true
            }
            R.id.action_sign_out -> {
                FirebaseRemoteManager.signOutHostAccount()
                showAdminLoginDialog()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    private fun showAdminLoginDialog() {
        val builder = AlertDialog.Builder(this)
        builder.setTitle("🔒 Admin Login Required")
        builder.setCancelable(false)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 30, 50, 30)
        }

        val etEmail = EditText(this).apply {
            hint = "Admin Email"
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val etPassword = EditText(this).apply {
            hint = "Password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        val tvForgotPassword = TextView(this).apply {
            text = "Forgot Password?"
            setTextColor(android.graphics.Color.parseColor("#2563EB"))
            textSize = 14f
            setPadding(0, 16, 0, 16)
            setOnClickListener {
                val email = etEmail.text.toString().trim()
                if (email.isNotEmpty()) {
                    FirebaseRemoteManager.sendPasswordResetEmail(email) { success, msg ->
                        handler.post {
                            Toast.makeText(this@ControllerActivity, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                } else {
                    Toast.makeText(this@ControllerActivity, "Please enter your admin email first", Toast.LENGTH_SHORT).show()
                }
            }
        }

        layout.addView(etEmail)
        layout.addView(etPassword)
        layout.addView(tvForgotPassword)
        builder.setView(layout)

        builder.setPositiveButton("Sign In") { _, _ ->
            val email = etEmail.text.toString().trim()
            val pass = etPassword.text.toString().trim()
            if (email.isNotEmpty() && pass.isNotEmpty()) {
                FirebaseRemoteManager.signInHostAccount(email, pass) { success, msg ->
                    handler.post {
                        if (success) {
                            Toast.makeText(this, "Signed in as Admin", Toast.LENGTH_SHORT).show()
                        } else {
                            // If sign-in fails, offer to try creating it or show error
                            Toast.makeText(this, "Login failed: $msg", Toast.LENGTH_LONG).show()
                            showAdminLoginDialog()
                        }
                    }
                }
            } else {
                Toast.makeText(this, "Please enter email and password", Toast.LENGTH_SHORT).show()
                showAdminLoginDialog()
            }
        }

        builder.setNeutralButton("Forgot Password?") { _, _ ->
            val email = etEmail.text.toString().trim()
            if (email.isNotEmpty()) {
                FirebaseRemoteManager.sendPasswordResetEmail(email) { success, msg ->
                    handler.post {
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                        showAdminLoginDialog()
                    }
                }
            } else {
                Toast.makeText(this, "Please enter your admin email first", Toast.LENGTH_SHORT).show()
                showAdminLoginDialog()
            }
        }
        
        builder.show()
    }

    override fun onResume() {
        super.onResume()
        updateConnectedDevicesUi()
        handler.post(refreshConnectedDevicesRunnable)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshConnectedDevicesRunnable)
    }

    private fun initViews() {
        etTargetIp = findViewById(R.id.etTargetIp)
        btnConnect = findViewById(R.id.btnConnect)
        webViewRemote = findViewById(R.id.webViewRemote)
        imageViewRemote = findViewById(R.id.imageViewRemote)
        webViewMap = findViewById(R.id.webViewMap)
        tvLocationCoordinates = findViewById(R.id.tvLocationCoordinates)
        btnCtrlScreenOff = findViewById(R.id.btnCtrlScreenOff)
        btnCtrlScreenOn = findViewById(R.id.btnCtrlScreenOn)
        btnCtrlPowerMenu = findViewById(R.id.btnCtrlPowerMenu)
        btnCtrlBack = findViewById(R.id.btnCtrlBack)
        btnCtrlHome = findViewById(R.id.btnCtrlHome)
        btnCtrlRecents = findViewById(R.id.btnCtrlRecents)
        btnCtrlBlur = findViewById(R.id.btnCtrlBlur)
        btnCtrlFlashlightOn = findViewById(R.id.btnCtrlFlashlightOn)
        btnCtrlFlashlightOff = findViewById(R.id.btnCtrlFlashlightOff)
        btnCtrlVibrate = findViewById(R.id.btnCtrlVibrate)
        btnCtrlVolUp = findViewById(R.id.btnCtrlVolUp)
        btnCtrlVolDown = findViewById(R.id.btnCtrlVolDown)

        tvTotalHosts = findViewById(R.id.tvTotalHosts)
        tvOnlineHosts = findViewById(R.id.tvOnlineHosts)
        tvOfflineHosts = findViewById(R.id.tvOfflineHosts)
        tvActiveConnections = findViewById(R.id.tvActiveConnections)
        etSearchHost = findViewById(R.id.etSearchHost)

        tvAdminDeviceCount = findViewById(R.id.tvAdminDeviceCount)
        btnRefreshDevices = findViewById(R.id.btnRefreshDevices)
        rvConnectedDevices = findViewById(R.id.rvConnectedDevices)
        tvNoDevices = findViewById(R.id.tvNoDevices)

        devicesAdapter = DevicesAdapter(
            devices = emptyList(),
            onBlockToggle = { device ->
                updateConnectedDevicesUi()
            },
            onDeviceClick = { device ->
                val targetCode = if (device.roomCode.isNotEmpty()) device.roomCode else device.ipAddress
                if (targetCode.isNotEmpty()) {
                    etTargetIp.setText(targetCode)
                    Toast.makeText(this, "Connecting to ${device.deviceName.ifEmpty { "Host" }} ($targetCode)...", Toast.LENGTH_SHORT).show()
                    if (device.deviceId.isNotEmpty()) {
                        FirebaseRemoteManager.sendConnectionRequest(device.deviceId, "Controller") { _, _ -> }
                    }
                    btnConnect.performClick()
                } else {
                    Toast.makeText(this, "Selected device has no valid Room Code or IP address", Toast.LENGTH_SHORT).show()
                }
            }
        )
        rvConnectedDevices.layoutManager = LinearLayoutManager(this)
        rvConnectedDevices.adapter = devicesAdapter

        etSearchHost.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                updateDashboardAndDevices(allRegisteredHosts)
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        webViewRemote.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        webViewRemote.webViewClient = WebViewClient()

        webViewMap.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
        }
        webViewMap.webViewClient = WebViewClient()

        val mapHtml = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css" />
                <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
                <style>
                    body, html { height: 100%; margin: 0; padding: 0; background: #0f172a; }
                    #map { width: 100%; height: 100%; }
                </style>
            </head>
            <body>
                <div id="map"></div>
                <script>
                    var map = L.map('map', { zoomControl: false }).setView([0, 0], 2);
                    L.tileLayer('https://{s}.google.com/vt/lyrs=m&x={x}&y={y}&z={z}', {
                        maxZoom: 20,
                        subdomains: ['mt0', 'mt1', 'mt2', 'mt3'],
                        attribution: '© Google Maps'
                    }).addTo(map);

                    var hostMarker = L.marker([0, 0]).addTo(map).bindPopup("<b>Lost Phone (Host)</b>");
                    var ctrlMarker = L.marker([0, 0], {
                        icon: L.divIcon({
                            className: 'ctrl-marker',
                            html: '<div style="background:#3b82f6; width:16px; height:16px; border-radius:50%; border:3px solid white; box-shadow:0 0 10px rgba(59,130,246,0.8);"></div>',
                            iconSize: [16, 16]
                        })
                    }).addTo(map).bindPopup("<b>Your Location (Controller)</b>");

                    var routeLine = L.polyline([], {color: '#3b82f6', weight: 5, opacity: 0.8, dashArray: '10, 10'}).addTo(map);

                    var hasHostLoc = false;
                    var hasCtrlLoc = false;
                    var lastHostLat = 0, lastHostLng = 0;
                    var lastCtrlLat = 0, lastCtrlLng = 0;

                    function recenter() {
                        map.invalidateSize();
                        if (hasHostLoc) {
                            map.setView([lastHostLat, lastHostLng], 17, { animate: false });
                        }
                    }
                    setTimeout(recenter, 0);
                    setTimeout(recenter, 250);

                    function updateLocation(lat, lng) {
                        lastHostLat = lat;
                        lastHostLng = lng;
                        hasHostLoc = true;
                        hostMarker.setLatLng([lat, lng]);
                        updateRouteAndBounds();
                    }

                    function updateControllerLocation(lat, lng) {
                        lastCtrlLat = lat;
                        lastCtrlLng = lng;
                        hasCtrlLoc = true;
                        ctrlMarker.setLatLng([lat, lng]);
                        updateRouteAndBounds();
                    }

                    function updateRouteAndBounds() {
                        if (hasHostLoc && hasCtrlLoc) {
                            var points = [[lastCtrlLat, lastCtrlLng], [lastHostLat, lastHostLng]];
                            routeLine.setLatLngs(points);
                            var bounds = L.latLngBounds(points);
                            map.fitBounds(bounds, { padding: [50, 50], maxZoom: 17 });
                        } else if (hasHostLoc) {
                            map.setView([lastHostLat, lastHostLng], 17, { animate: true });
                        }
                    }
                </script>
            </body>
            </html>
        """.trimIndent()
        webViewMap.loadDataWithBaseURL("https://myremote.com", mapHtml, "text/html", "utf-8", null)
    }

    private fun setupDevicesListeners() {
        btnRefreshDevices.setOnClickListener {
            updateConnectedDevicesUi()
        }
    }

    private fun updateConnectedDevicesUi() {
        if (allRegisteredHosts.isNotEmpty()) {
            updateDashboardAndDevices(allRegisteredHosts)
        } else {
            tvAdminDeviceCount.text = "Target Controller Ready"
            tvNoDevices.visibility = View.VISIBLE
            tvNoDevices.text = "Enter Host IP or Room Code above to connect"
            rvConnectedDevices.visibility = View.GONE
        }
    }

    private fun hostIsReachable(hostIp: String): Boolean {
        return try {
            val connection = (URL("http://$hostIp:8080/api/status").openConnection() as HttpURLConnection).apply {
                connectTimeout = 700
                readTimeout = 700
                requestMethod = "GET"
                useCaches = false
            }
            val code = connection.responseCode
            connection.disconnect()
            code == 200
        } catch (e: Exception) {
            false
        }
    }

    private fun updateDashboardAndDevices(hosts: List<ConnectedDevice>) {
        allRegisteredHosts = hosts

        val total = hosts.size
        val online = hosts.count { it.status == "Online" }
        val offline = hosts.count { it.status == "Offline" }
        val active = hosts.count { it.status == "Connected" }

        tvTotalHosts.text = total.toString()
        tvOnlineHosts.text = online.toString()
        tvOfflineHosts.text = offline.toString()
        tvActiveConnections.text = active.toString()

        val query = etSearchHost.text.toString().trim().lowercase()
        val filtered = if (query.isEmpty()) {
            hosts
        } else {
            hosts.filter {
                it.deviceName.lowercase().contains(query) ||
                it.deviceId.lowercase().contains(query) ||
                it.ipAddress.lowercase().contains(query) ||
                it.status.lowercase().contains(query)
            }
        }

        tvAdminDeviceCount.text = "${filtered.size} Registered Hosts"
        if (filtered.isEmpty()) {
            rvConnectedDevices.visibility = View.GONE
            tvNoDevices.visibility = View.VISIBLE
            tvNoDevices.text = if (query.isEmpty()) "No registered hosts available" else "No hosts match search criteria"
        } else {
            rvConnectedDevices.visibility = View.VISIBLE
            tvNoDevices.visibility = View.GONE
            devicesAdapter.updateDevices(filtered)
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

    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownTime = 0L

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupImageViewTouchListener() {
        imageViewRemote.setOnTouchListener { view, event ->
            val roomCode = etTargetIp.text.toString().trim()
            if (roomCode.isEmpty()) return@setOnTouchListener false

            val viewWidth = view.width.toFloat()
            val viewHeight = view.height.toFloat()
            if (viewWidth <= 0 || viewHeight <= 0) return@setOnTouchListener false

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    touchDownX = event.x / viewWidth
                    touchDownY = event.y / viewHeight
                    touchDownTime = System.currentTimeMillis()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val upX = event.x / viewWidth
                    val upY = event.y / viewHeight
                    val dx = Math.abs(upX - touchDownX)
                    val dy = Math.abs(upY - touchDownY)

                    if (dx < 0.05f && dy < 0.05f) {
                        FirebaseRemoteManager.sendRemoteCommand(roomCode, "tap", x = touchDownX, y = touchDownY) { _, _ -> }
                    } else {
                        FirebaseRemoteManager.sendRemoteCommand(roomCode, "swipe", x = touchDownX, y = touchDownY, x2 = upX, y2 = upY) { _, _ -> }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun showRemoteFrame(bitmap: Bitmap) {
        val dropped = pendingRemoteBitmap.getAndSet(bitmap)
        if (dropped != null && dropped != bitmap && !dropped.isRecycled) {
            dropped.recycle()
        }
        if (remoteDrawPosted.compareAndSet(false, true)) {
            imageViewRemote.post {
                remoteDrawPosted.set(false)
                val next = pendingRemoteBitmap.getAndSet(null) ?: return@post
                imageViewRemote.setImageBitmap(next)
            }
        }
    }

    private fun setupControllerListeners() {
        btnConnect.setOnClickListener {
            val rawInput = etTargetIp.text.toString().trim()
            if (rawInput.isEmpty()) {
                Toast.makeText(this, "Enter target IP or Room Code", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (rawInput.length == 6 && rawInput.all { it.isDigit() }) {
                webViewRemote.visibility = View.GONE
                imageViewRemote.visibility = View.VISIBLE
                Toast.makeText(this, "Connecting Online to Room $rawInput...", Toast.LENGTH_SHORT).show()

                var announced = false
                var switchedToDirect = false
                FirebaseRemoteManager.connectAsController(rawInput, { bitmap ->
                    if (!switchedToDirect) showRemoteFrame(bitmap)
                }, { success, statusMsg ->
                    handler.post {
                        if (switchedToDirect) return@post
                        if (success) {
                            if (!announced) {
                                announced = true
                                Toast.makeText(this@ControllerActivity, statusMsg, Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            announced = false
                            Toast.makeText(this@ControllerActivity, statusMsg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }, { hostIps ->
                    hostIps.forEach { hostIp ->
                        thread(name = "direct-probe") {
                            if (!hostIsReachable(hostIp)) return@thread
                            handler.post {
                                if (switchedToDirect) return@post
                                switchedToDirect = true
                                FirebaseRemoteManager.disconnectController()
                                imageViewRemote.visibility = View.GONE
                                webViewRemote.visibility = View.VISIBLE
                                webViewRemote.loadUrl("http://$hostIp:8080/")
                                Toast.makeText(this@ControllerActivity, "Direct connection", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }, { lat, lng, speed, bearing ->
                    handler.post {
                        val dir = getCompassDirection(bearing)
                        tvLocationCoordinates.text = "Lat: ${String.format("%.4f", lat)}, Lng: ${String.format("%.4f", lng)} • ${String.format("%.1f", speed)} km/h ($dir)"
                        webViewMap.evaluateJavascript("updateLocation($lat, $lng, $speed, '$dir');", null)
                    }
                })
            } else {
                FirebaseRemoteManager.disconnectController()
                imageViewRemote.visibility = View.GONE
                webViewRemote.visibility = View.VISIBLE
                val formattedUrl = formatUrl(rawInput)
                webViewRemote.loadUrl(formattedUrl)
            }
        }

        btnCtrlScreenOff.setOnClickListener { sendRemoteCommand("screen_off") }
        btnCtrlScreenOn.setOnClickListener { sendRemoteCommand("screen_on") }
        btnCtrlPowerMenu.setOnClickListener { sendRemoteCommand("power_menu") }
        btnCtrlBack.setOnClickListener { sendRemoteCommand("back") }
        btnCtrlHome.setOnClickListener { sendRemoteCommand("home") }
        btnCtrlRecents.setOnClickListener { sendRemoteCommand("recents") }
        btnCtrlBlur.setOnClickListener { sendRemoteCommand("blur_toggle") }
        btnCtrlFlashlightOn.setOnClickListener { sendRemoteCommand("flashlight_on") }
        btnCtrlFlashlightOff.setOnClickListener { sendRemoteCommand("flashlight_off") }
        btnCtrlVibrate.setOnClickListener { sendRemoteCommand("vibrate") }
        btnCtrlVolUp.setOnClickListener { sendRemoteCommand("volume_up") }
        btnCtrlVolDown.setOnClickListener { sendRemoteCommand("volume_down") }
    }

    private fun sendRemoteCommand(cmd: String) {
        val rawInput = etTargetIp.text.toString().trim()
        if (rawInput.isEmpty()) {
            Toast.makeText(this, "Enter target IP or Room Code first", Toast.LENGTH_SHORT).show()
            return
        }

        if (rawInput.length == 6 && rawInput.all { it.isDigit() }) {
            FirebaseRemoteManager.sendRemoteCommand(rawInput, cmd) { success, msg ->
                handler.post {
                    Toast.makeText(this@ControllerActivity, msg, Toast.LENGTH_SHORT).show()
                }
            }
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
                    handler.post {
                        Toast.makeText(this@ControllerActivity, "Command executed: $cmd", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    handler.post {
                        Toast.makeText(this@ControllerActivity, "HTTP Error: $responseCode", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                handler.post {
                    Toast.makeText(this@ControllerActivity, "Failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showFullscreenStreamDialog() {
        val rawInput = etTargetIp.text.toString().trim()
        if (rawInput.isEmpty()) {
            Toast.makeText(this, "Connect to a target IP or Room Code first", Toast.LENGTH_SHORT).show()
            return
        }

        val dialog = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val frame = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(android.graphics.Color.BLACK)
        }

        if (rawInput.length == 6 && rawInput.all { it.isDigit() }) {
            val fullImageView = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(imageViewRemote.drawable)
            }

            var fsTouchDownX = 0f
            var fsTouchDownY = 0f
            fullImageView.setOnTouchListener { view, event ->
                val viewWidth = view.width.toFloat()
                val viewHeight = view.height.toFloat()
                if (viewWidth <= 0 || viewHeight <= 0) return@setOnTouchListener false

                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        fsTouchDownX = event.x / viewWidth
                        fsTouchDownY = event.y / viewHeight
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val upX = event.x / viewWidth
                        val upY = event.y / viewHeight
                        val dx = Math.abs(upX - fsTouchDownX)
                        val dy = Math.abs(upY - fsTouchDownY)

                        if (dx < 0.05f && dy < 0.05f) {
                            view.performClick()
                            FirebaseRemoteManager.sendRemoteCommand(rawInput, "tap", x = fsTouchDownX, y = fsTouchDownY) { _, _ -> }
                        } else {
                            view.performClick()
                            FirebaseRemoteManager.sendRemoteCommand(rawInput, "swipe", x = fsTouchDownX, y = fsTouchDownY, x2 = upX, y2 = upY) { _, _ -> }
                        }
                        true
                    }
                    else -> false
                }
            }

            frame.addView(fullImageView)

            FirebaseRemoteManager.connectAsController(rawInput, { bitmap ->
                fullImageView.post {
                    if (dialog.isShowing) {
                        val drawable = android.graphics.drawable.BitmapDrawable(resources, bitmap).apply {
                            isFilterBitmap = false
                        }
                        fullImageView.setImageDrawable(drawable)
                    }
                }
            }, { _, _ -> }, {}, { _, _, _, _ -> })

            dialog.setOnDismissListener {
                // Re-connect normal controller stream
                btnConnect.performClick()
            }
        } else {
            val fullWebView = WebView(this).apply {
                layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                webViewClient = WebViewClient()
                loadUrl(formatUrl(rawInput))
            }
            frame.addView(fullWebView)
        }

        val btnExit = Button(this).apply {
            text = "✕ Exit Fullscreen"
            setTextColor(android.graphics.Color.WHITE)
            setBackgroundColor(android.graphics.Color.parseColor("#99000000"))
            setPadding(32, 16, 32, 16)
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.END
                setMargins(32, 32, 32, 32)
            }
            setOnClickListener { dialog.dismiss() }
        }
        frame.addView(btnExit)

        dialog.setContentView(frame)
        dialog.show()
    }

    private fun showActiveDevicesDialog() {
        val dialogRecyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@ControllerActivity)
            setPadding(32, 24, 32, 24)
            clipToPadding = false
        }

        val dialogAdapter = DevicesAdapter(
            devices = allRegisteredHosts,
            onBlockToggle = { device ->
                updateConnectedDevicesUi()
            },
            onDeviceClick = { device ->
                val details = buildString {
                    append("Device: ${device.deviceName.ifEmpty { "Android Host" }}\n")
                    append("Device ID: ${device.deviceId}\n")
                    append("IP Address: ${device.ipAddress}\n")
                    append("Room Code: ${device.roomCode.ifEmpty { "N/A" }}\n")
                    append("Android Version: ${device.androidVersion}\n")
                    append("Battery: 🔋 ${device.batteryPct}% ${if (device.isCharging) "(Charging ⚡)" else ""}\n")
                    append("Status: ${device.status.uppercase()}\n")
                    append("Requests: ${device.requestCount}")
                }

                AlertDialog.Builder(this)
                    .setTitle("📱 Host Device Details")
                    .setMessage(details)
                    .setPositiveButton("Connect") { _, _ ->
                        val targetCode = if (device.roomCode.isNotEmpty()) device.roomCode else device.ipAddress
                        if (targetCode.isNotEmpty()) {
                            etTargetIp.setText(targetCode)
                            Toast.makeText(this, "Connecting to ${device.deviceName} ($targetCode)...", Toast.LENGTH_SHORT).show()
                            if (device.deviceId.isNotEmpty()) {
                                FirebaseRemoteManager.sendConnectionRequest(device.deviceId, "Controller") { _, _ -> }
                            }
                            btnConnect.performClick()
                        } else {
                            Toast.makeText(this, "Selected device has no valid Room Code or IP address", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNeutralButton("🚨 Ring Siren") { _, _ ->
                        if (device.roomCode.isNotEmpty()) {
                            FirebaseRemoteManager.sendRemoteCommand(device.roomCode, "play_siren") { _, _ -> }
                            Toast.makeText(this, "Ringing siren on ${device.deviceName}...", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this, "Device has no room code", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
        )
        dialogRecyclerView.adapter = dialogAdapter

        AlertDialog.Builder(this)
            .setTitle("📱 Active / Registered Devices")
            .setView(dialogRecyclerView)
            .setPositiveButton("Close", null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun startControllerGpsTracking() {
        try {
            val locationManager = getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
            if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                locationManager.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER, 3000L, 2f) { loc ->
                    val lat = loc.latitude
                    val lng = loc.longitude
                    webViewMap.evaluateJavascript("updateControllerLocation($lat, $lng);", null)
                }
            } else {
                androidx.core.app.ActivityCompat.requestPermissions(this, arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 101)
            }
        } catch (_: Exception) {}
    }

    private fun checkBiometricAuth() {
        try {
            val executor = androidx.core.content.ContextCompat.getMainExecutor(this)
            val biometricPrompt = androidx.biometric.BiometricPrompt(this, executor,
                object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: androidx.biometric.BiometricPrompt.AuthenticationResult) {
                        Toast.makeText(applicationContext, "Biometric Verified", Toast.LENGTH_SHORT).show()
                    }
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (FirebaseRemoteManager.getCurrentUser() == null) {
                            showAdminLoginDialog()
                        }
                    }
                    override fun onAuthenticationFailed() {}
                })

            val promptInfo = androidx.biometric.BiometricPrompt.PromptInfo.Builder()
                .setTitle("🔒 My Remote Security")
                .setSubtitle("Authenticate to access remote dashboard")
                .setNegativeButtonText("Use Password")
                .build()

            biometricPrompt.authenticate(promptInfo)
        } catch (_: Exception) {}
    }

    private fun toggleAppTheme() {
        val prefs = getSharedPreferences("my_remote_prefs", Context.MODE_PRIVATE)
        val isDark = prefs.getBoolean("is_dark_theme", true)
        val newDark = !isDark
        prefs.edit().putBoolean("is_dark_theme", newDark).apply()
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
            if (newDark) androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
            else androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
        )
        Toast.makeText(this, if (newDark) "Dark Mode Enabled" else "Light Mode Enabled", Toast.LENGTH_SHORT).show()
    }

    private fun showFavoritesDialog() {
        val prefs = getSharedPreferences("my_remote_prefs", Context.MODE_PRIVATE)
        val favorites = prefs.getStringSet("saved_favorites", emptySet())?.toList().orEmpty()

        if (favorites.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("⭐ Saved Favorites")
                .setMessage("No saved favorite rooms/devices yet.\n\nYou can save the current Room Code or IP by clicking 'Save Current'.")
                .setPositiveButton("Save Current") { _, _ ->
                    val currentInput = etTargetIp.text.toString().trim()
                    if (currentInput.isNotEmpty()) {
                        val set = favorites.toMutableSet()
                        set.add(currentInput)
                        prefs.edit().putStringSet("saved_favorites", set).apply()
                        Toast.makeText(this, "Saved $currentInput to Favorites", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("Close", null)
                .show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("⭐ Saved Favorites")
            .setItems(favorites.toTypedArray()) { _, which ->
                val selected = favorites[which]
                etTargetIp.setText(selected)
                Toast.makeText(this, "Loaded $selected", Toast.LENGTH_SHORT).show()
                btnConnect.performClick()
            }
            .setPositiveButton("Save Current") { _, _ ->
                val currentInput = etTargetIp.text.toString().trim()
                if (currentInput.isNotEmpty()) {
                    val set = favorites.toMutableSet()
                    set.add(currentInput)
                    prefs.edit().putStringSet("saved_favorites", set).apply()
                    Toast.makeText(this, "Saved $currentInput to Favorites", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun getCompassDirection(bearing: Float): String {
        val directions = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW", "N")
        val index = ((bearing + 22.5) / 45).toInt() % 8
        return directions[index]
    }
}
