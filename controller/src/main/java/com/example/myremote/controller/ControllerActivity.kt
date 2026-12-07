package com.example.myremote.controller

import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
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

    private lateinit var tvAdminDeviceCount: TextView
    private lateinit var btnRefreshDevices: Button
    private lateinit var rvConnectedDevices: RecyclerView
    private lateinit var tvNoDevices: TextView
    private lateinit var devicesAdapter: DevicesAdapter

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

        initViews()
        setupControllerListeners()
        setupDevicesListeners()
        setupImageViewTouchListener()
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
                etTargetIp.setText(device.ipAddress)
                Toast.makeText(this, "Target IP set to ${device.ipAddress}", Toast.LENGTH_SHORT).show()
            }
        )
        rvConnectedDevices.layoutManager = LinearLayoutManager(this)
        rvConnectedDevices.adapter = devicesAdapter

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
                    var map = L.map('map').setView([0, 0], 2);
                    L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
                        maxZoom: 19,
                        attribution: '© OpenStreetMap'
                    }).addTo(map);
                    var marker = L.marker([0, 0]).addTo(map);
                    function recenter() {
                        map.invalidateSize();
                        map.setView(marker.getLatLng(), map.getZoom(), { animate: false });
                    }
                    setTimeout(recenter, 0);
                    setTimeout(recenter, 250);

                    function updateLocation(lat, lng) {
                        var newLatLng = new L.LatLng(lat, lng);
                        marker.setLatLng(newLatLng);
                        map.setView(newLatLng, 15, { animate: false });
                        setTimeout(recenter, 50);
                    }
                </script>
            </body>
            </html>
        """.trimIndent()
        webViewMap.loadDataWithBaseURL("https://example.com", mapHtml, "text/html", "utf-8", null)
    }

    private fun setupDevicesListeners() {
        btnRefreshDevices.setOnClickListener {
            updateConnectedDevicesUi()
        }
    }

    private fun updateConnectedDevicesUi() {
        tvAdminDeviceCount.text = "Target Controller Ready"
        tvNoDevices.visibility = View.VISIBLE
        tvNoDevices.text = "Enter Host IP or Room Code above to connect"
        rvConnectedDevices.visibility = View.GONE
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
            if (roomCode.length != 6 || !roomCode.all { it.isDigit() }) return@setOnTouchListener false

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
                val previous = (imageViewRemote.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                imageViewRemote.setImageBitmap(next)
                if (previous != null && previous != next && !previous.isRecycled) {
                    previous.recycle()
                }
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
                }, { lat, lng ->
                    handler.post {
                        tvLocationCoordinates.text = "Lat: $lat, Lng: $lng"
                        webViewMap.evaluateJavascript("updateLocation($lat, $lng);", null)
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
}
