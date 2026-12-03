package com.example.myremote

import android.Manifest
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class MainActivity : AppCompatActivity() {

    private lateinit var tabLayout: TabLayout
    private lateinit var layoutHostMode: ScrollView
    private lateinit var layoutControllerMode: View
    private lateinit var layoutAdminMode: View

    // Host Mode Views
    private lateinit var tvServerStatus: TextView
    private lateinit var tvServerUrl: TextView
    private lateinit var tvFirebaseRoomCode: TextView
    private lateinit var btnToggleServer: Button
    private lateinit var btnEnableAccessibility: Button
    private lateinit var btnEnableDeviceAdmin: Button

    // Host Account Views
    private lateinit var tvHostAccountEmail: TextView
    private lateinit var btnHostAccountAuth: Button
    private lateinit var btnHostAccountSignOut: Button

    // Controller Mode Views
    private lateinit var etTargetIp: EditText
    private lateinit var btnConnect: Button
    private lateinit var webViewRemote: WebView
    private lateinit var imageViewRemote: ImageView
    private val pendingRemoteBitmap = AtomicReference<Bitmap?>(null)
    private val remoteDrawPosted = AtomicBoolean(false)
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

    private var privilegeSetupActive = false
    private var privilegePromptShowing = false
    private var skippedPrivilegeSetup = false
    private var notificationRequestForSetup = false
    private var awaitingPrivilege: String? = null

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (notificationRequestForSetup) {
            notificationRequestForSetup = false
            if (!isGranted) {
                Toast.makeText(this, "Notification permission required for background service", Toast.LENGTH_SHORT).show()
            }
            if (privilegeSetupActive) {
                continueHostPrivileges("notifications")
            }
            return@registerForActivityResult
        }
        if (isGranted) {
            requestScreenCapture()
        } else {
            Toast.makeText(this, "Notification permission required for background service", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        FirebaseRemoteManager.init(this)

        initViews()
        setupTabs()
        setupHostListeners()
        setupAccountListeners()
        setupControllerListeners()
        setupAdminListeners()
        setupImageViewTouchListener()
    }

    override fun onResume() {
        super.onResume()
        updateHostUi()
        updateAccountUi()
        if (layoutAdminMode.visibility == View.VISIBLE) {
            updateAdminUi()
        }
        if (privilegeSetupActive && awaitingPrivilege != null) {
            val finished = awaitingPrivilege
            awaitingPrivilege = null
            continueHostPrivileges(finished)
        } else if (!privilegeSetupActive) {
            promptHostPrivileges()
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
        tvFirebaseRoomCode = findViewById(R.id.tvFirebaseRoomCode)
        btnToggleServer = findViewById(R.id.btnToggleServer)
        btnEnableAccessibility = findViewById(R.id.btnEnableAccessibility)
        btnEnableDeviceAdmin = findViewById(R.id.btnEnableDeviceAdmin)

        tvHostAccountEmail = findViewById(R.id.tvHostAccountEmail)
        btnHostAccountAuth = findViewById(R.id.btnHostAccountAuth)
        btnHostAccountSignOut = findViewById(R.id.btnHostAccountSignOut)

        etTargetIp = findViewById(R.id.etTargetIp)
        btnConnect = findViewById(R.id.btnConnect)
        webViewRemote = findViewById(R.id.webViewRemote)
        imageViewRemote = findViewById(R.id.imageViewRemote)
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
            openAccessibilitySettings()
        }

        btnEnableDeviceAdmin.setOnClickListener {
            openDeviceAdminSettings()
        }
    }

    private fun isDeviceAdminActive(): Boolean {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val compName = ComponentName(this, RemoteDeviceAdminReceiver::class.java)
        return dpm.isAdminActive(compName)
    }

    private fun needsNotificationPermission(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    }

    private fun promptHostPrivileges() {
        if (privilegePromptShowing || skippedPrivilegeSetup || privilegeSetupActive) return
        if (RemoteAccessibilityService.isEnabled(this) && isDeviceAdminActive() && !needsNotificationPermission()) return

        val missing = buildString {
            append("Android cannot turn these on by itself when the app is installed. Allow each one on this phone.\n")
            if (!RemoteAccessibilityService.isEnabled(this@MainActivity)) {
                append("\n• Accessibility: touch, Back, Home, power menu, and lock")
            }
            if (!isDeviceAdminActive()) {
                append("\n• Device admin: screen-off lock")
            }
            if (needsNotificationPermission()) {
                append("\n• Notifications: keep the remote server running")
            }
        }
        privilegePromptShowing = true
        AlertDialog.Builder(this)
            .setTitle("Allow remote control")
            .setMessage(missing)
            .setPositiveButton("Continue") { _, _ ->
                privilegePromptShowing = false
                privilegeSetupActive = true
                continueHostPrivileges(null)
            }
            .setNegativeButton("Later") { _, _ ->
                privilegePromptShowing = false
                skippedPrivilegeSetup = true
            }
            .setOnCancelListener {
                privilegePromptShowing = false
                skippedPrivilegeSetup = true
            }
            .show()
    }

    private fun continueHostPrivileges(finished: String?) {
        if (!privilegeSetupActive) return
        if (needsNotificationPermission() && finished != "notifications") {
            awaitingPrivilege = "notifications"
            notificationRequestForSetup = true
            requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (!RemoteAccessibilityService.isEnabled(this) && finished != "accessibility") {
            awaitingPrivilege = "accessibility"
            openAccessibilitySettings()
            return
        }
        if (!isDeviceAdminActive() && finished != "admin") {
            awaitingPrivilege = "admin"
            openDeviceAdminSettings()
            return
        }
        privilegeSetupActive = false
        awaitingPrivilege = null
        if (RemoteAccessibilityService.isEnabled(this) && isDeviceAdminActive() && !needsNotificationPermission()) {
            Toast.makeText(this, "Remote control permissions are on. Start Remote Server to allow screen capture.", Toast.LENGTH_LONG).show()
        }
    }

    private fun openAccessibilitySettings() {
        openAccessibilityServicePage()
    }

    private fun openAccessibilityServicePage() {
        val component = ComponentName(this, RemoteAccessibilityService::class.java)
        val details = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").apply {
            putExtra(Intent.EXTRA_COMPONENT_NAME, component.flattenToString())
            putExtra(":settings:fragment_args_key", component.flattenToString())
        }
        val fallback = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            val args = Bundle().apply {
                putString(":settings:fragment_args_key", component.flattenToString())
            }
            putExtra(":settings:fragment_args_key", component.flattenToString())
            putExtra(":settings:show_fragment_args", args)
        }
        try {
            startActivity(details)
        } catch (_: Exception) {
            startActivity(fallback)
        }
    }

    private fun openDeviceAdminSettings() {
        val compName = ComponentName(this, RemoteDeviceAdminReceiver::class.java)
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, compName)
            putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Required to turn screen off / lock device remotely.")
        }
        startActivity(intent)
    }

    private fun setupAccountListeners() {
        btnHostAccountAuth.setOnClickListener {
            showAccountAuthDialog()
        }

        btnHostAccountSignOut.setOnClickListener {
            FirebaseRemoteManager.signOutHostAccount()
            updateAccountUi()
            Toast.makeText(this, "Signed out of Host Account", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAccountResult(success: Boolean, message: String) {
        updateAccountUi()
        if (success) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Account")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun updateAccountUi() {
        val user = FirebaseRemoteManager.getCurrentUser()
        if (user != null) {
            val emailText = if (user.isAnonymous) "Signed in as Guest Host" else "Host Account: ${user.email}"
            tvHostAccountEmail.text = emailText
            btnHostAccountAuth.visibility = View.GONE
            btnHostAccountSignOut.visibility = View.VISIBLE
        } else {
            tvHostAccountEmail.text = "Status: Not signed in"
            btnHostAccountAuth.visibility = View.VISIBLE
            btnHostAccountSignOut.visibility = View.GONE
        }
    }

    private fun showAccountAuthDialog() {
        val builder = AlertDialog.Builder(this)
        builder.setTitle("Host Phone Account")

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 30, 50, 30)
        }

        val etEmail = EditText(this).apply {
            hint = "Email Address"
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val etPassword = EditText(this).apply {
            hint = "Password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        layout.addView(etEmail)
        layout.addView(etPassword)
        builder.setView(layout)

        builder.setPositiveButton("Sign In") { _, _ ->
            val email = etEmail.text.toString().trim()
            val pass = etPassword.text.toString().trim()
            if (email.isNotEmpty() && pass.length >= 6) {
                FirebaseRemoteManager.signInHostAccount(email, pass) { success, msg ->
                    handler.post { showAccountResult(success, msg) }
                }
            } else {
                Toast.makeText(this, "Enter an email and a password of at least 6 characters", Toast.LENGTH_SHORT).show()
            }
        }

        builder.setNegativeButton("Register") { _, _ ->
            val email = etEmail.text.toString().trim()
            val pass = etPassword.text.toString().trim()
            if (email.isNotEmpty() && pass.length >= 6) {
                FirebaseRemoteManager.signUpHostAccount(email, pass) { success, msg ->
                    handler.post { showAccountResult(success, msg) }
                }
            } else {
                Toast.makeText(this, "Enter an email and a password of at least 6 characters", Toast.LENGTH_SHORT).show()
            }
        }

        builder.setNeutralButton("Guest Sign In") { _, _ ->
            FirebaseRemoteManager.signInAnonymously { success, msg ->
                handler.post { showAccountResult(success, msg) }
            }
        }

        builder.show()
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
                                Toast.makeText(this@MainActivity, statusMsg, Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            announced = false
                            Toast.makeText(this@MainActivity, statusMsg, Toast.LENGTH_SHORT).show()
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
                                Toast.makeText(this@MainActivity, "Direct connection", Toast.LENGTH_SHORT).show()
                            }
                        }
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
        val roomCode = FirebaseRemoteManager.getOrCreateRoomCode(this)

        tvFirebaseRoomCode.text = "Online Room Code (4G/Internet): $roomCode"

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
        if (RemoteAccessibilityService.isEnabled(this)) {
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
            Toast.makeText(this, "Enter target IP or Room Code first", Toast.LENGTH_SHORT).show()
            return
        }

        if (rawInput.length == 6 && rawInput.all { it.isDigit() }) {
            FirebaseRemoteManager.sendRemoteCommand(rawInput, cmd) { success, msg ->
                handler.post {
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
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
