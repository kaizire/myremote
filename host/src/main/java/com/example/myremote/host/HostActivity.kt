package com.example.myremote.host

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
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.myremote.core.DevicesAdapter
import com.example.myremote.core.FirebaseRemoteManager
import com.example.myremote.core.NetworkUtils

class HostActivity : AppCompatActivity() {

    private lateinit var tvServerStatus: TextView
    private lateinit var tvServerUrl: TextView
    private lateinit var tvFirebaseRoomCode: TextView
    private lateinit var btnToggleServer: Button
    private lateinit var btnEnableAccessibility: Button
    private lateinit var btnEnableDeviceAdmin: Button

    private lateinit var tvHostAccountEmail: TextView
    private lateinit var btnHostAccountAuth: Button
    private lateinit var btnHostAccountSignOut: Button

    private lateinit var tvHostDeviceCount: TextView
    private lateinit var btnRefreshHostDevices: Button
    private lateinit var rvHostConnectedDevices: RecyclerView
    private lateinit var tvNoConnectedDevices: TextView
    private lateinit var hostDevicesAdapter: DevicesAdapter

    private val handler = Handler(Looper.getMainLooper())

    private val refreshHostDevicesRunnable = object : Runnable {
        override fun run() {
            updateHostDevicesUi()
            handler.postDelayed(this, 2000)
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
        setContentView(R.layout.activity_host)

        FirebaseRemoteManager.init(this)
        FirebaseRemoteManager.ensureAdminAccount { _, _ ->
            handler.post { updateAccountUi() }
        }

        val roomCode = FirebaseRemoteManager.getOrCreateRoomCode(this)
        FirebaseRemoteManager.registerHostDevice(this, if (RemoteScreenService.isServiceRunning) "Connected" else "Online", roomCode)

        FirebaseRemoteManager.listenForConnectionRequests(this) { requestId, controllerId ->
            handler.post {
                Toast.makeText(this, "Connection requested by $controllerId. Starting session...", Toast.LENGTH_SHORT).show()
                checkPermissionsAndStart()
            }
        }

        initViews()
        setupHostListeners()
        setupAccountListeners()

        // Directly start server on launch
        handler.postDelayed({
            if (!RemoteScreenService.isServiceRunning) {
                checkPermissionsAndStart()
            }
        }, 800)
    }

    override fun onResume() {
        super.onResume()
        updateHostUi()
        updateAccountUi()
        updateHostDevicesUi()
        handler.post(refreshHostDevicesRunnable)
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
        handler.removeCallbacks(refreshHostDevicesRunnable)
    }

    private fun initViews() {
        tvServerStatus = findViewById(R.id.tvServerStatus)
        tvServerUrl = findViewById(R.id.tvServerUrl)
        tvFirebaseRoomCode = findViewById(R.id.tvFirebaseRoomCode)
        btnToggleServer = findViewById(R.id.btnToggleServer)
        btnEnableAccessibility = findViewById(R.id.btnEnableAccessibility)
        btnEnableDeviceAdmin = findViewById(R.id.btnEnableDeviceAdmin)

        tvHostAccountEmail = findViewById(R.id.tvHostAccountEmail)
        btnHostAccountAuth = findViewById(R.id.btnHostAccountAuth)
        btnHostAccountSignOut = findViewById(R.id.btnHostAccountSignOut)

        tvHostDeviceCount = findViewById(R.id.tvHostDeviceCount)
        btnRefreshHostDevices = findViewById(R.id.btnRefreshHostDevices)
        rvHostConnectedDevices = findViewById(R.id.rvHostConnectedDevices)
        tvNoConnectedDevices = findViewById(R.id.tvNoConnectedDevices)

        hostDevicesAdapter = DevicesAdapter(
            devices = emptyList(),
            onBlockToggle = { device ->
                RemoteHttpServer.instance?.setDeviceBlocked(device.ipAddress, !device.isBlocked)
                updateHostDevicesUi()
            }
        )
        rvHostConnectedDevices.layoutManager = LinearLayoutManager(this)
        rvHostConnectedDevices.adapter = hostDevicesAdapter

        btnRefreshHostDevices.setOnClickListener {
            updateHostDevicesUi()
        }
    }

    private fun updateHostDevicesUi() {
        val server = RemoteHttpServer.instance
        if (server == null || !RemoteScreenService.isServiceRunning) {
            tvHostDeviceCount.text = "Server is offline"
            hostDevicesAdapter.updateDevices(emptyList())
            rvHostConnectedDevices.visibility = View.GONE
            tvNoConnectedDevices.visibility = View.VISIBLE
            tvNoConnectedDevices.text = "Start Remote Server to view connected controllers"
            return
        }

        val devices = server.getConnectedDevices()
        tvHostDeviceCount.text = "${devices.size} Active Controllers Connected"

        if (devices.isEmpty()) {
            rvHostConnectedDevices.visibility = View.GONE
            tvNoConnectedDevices.visibility = View.VISIBLE
            tvNoConnectedDevices.text = "No controllers currently connected"
        } else {
            rvHostConnectedDevices.visibility = View.VISIBLE
            tvNoConnectedDevices.visibility = View.GONE
            hostDevicesAdapter.updateDevices(devices)
        }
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
            if (!RemoteAccessibilityService.isEnabled(this@HostActivity)) {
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

        val tvForgotPassword = TextView(this).apply {
            text = "Forgot Password?"
            setTextColor(android.graphics.Color.parseColor("#2563EB"))
            textSize = 14f
            setPadding(0, 16, 0, 16)
            setOnClickListener {
                val email = etEmail.text.toString().trim()
                if (email.isNotEmpty()) {
                    FirebaseRemoteManager.sendPasswordResetEmail(email) { success, msg ->
                        handler.post { showAccountResult(success, msg) }
                    }
                } else {
                    Toast.makeText(this@HostActivity, "Please enter your email address first", Toast.LENGTH_SHORT).show()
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
        val deviceId = FirebaseRemoteManager.getOrCreateDeviceId(this)

        FirebaseRemoteManager.registerHostDevice(this, if (isRunning) "Connected" else "Online", roomCode)

        tvFirebaseRoomCode.text = "Device ID: $deviceId\nRoom Code: $roomCode"

        if (isRunning) {
            tvServerStatus.text = "CONNECTED / RUNNING"
            tvServerStatus.setTextColor(ContextCompat.getColor(this, R.color.status_running))
            tvServerUrl.text = "http://$ipAddress:8080"
            btnToggleServer.text = "Stop Connection"
            btnToggleServer.setBackgroundColor(ContextCompat.getColor(this, R.color.status_stopped))
        } else {
            tvServerStatus.text = "REGISTERED (Awaiting Controller)"
            tvServerStatus.setTextColor(ContextCompat.getColor(this, R.color.md_theme_primary))
            tvServerUrl.text = "http://$ipAddress:8080 (Standby)"
            btnToggleServer.text = "Start Server"
            btnToggleServer.setBackgroundColor(ContextCompat.getColor(this, R.color.md_theme_primary))
        }

        if (RemoteAccessibilityService.isEnabled(this)) {
            btnEnableAccessibility.text = getString(R.string.permission_granted)
            btnEnableAccessibility.isEnabled = false
        } else {
            btnEnableAccessibility.text = getString(R.string.grant_permission)
            btnEnableAccessibility.isEnabled = true
        }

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
}
