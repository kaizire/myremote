# 📱 My Remote

An Android application that allows you to remotely control your cellphone, view its live screen layout, turn the screen on/off, open the system power menu, and manage connected devices.

---

## ✨ Features

- **📱 Live Screen Streaming**: Stream your target Android phone's live screen in real time over Wi-Fi.
- **⚡ Remote Screen Off**: Instantly lock and turn off the screen using Accessibility Service or Device Admin.
- **💡 Remote Screen On**: Wake up the device screen remotely over Wi-Fi with keyguard dismissal.
- **🔌 System Power Menu**: Trigger the system Power Off & Restart dialog remotely.
- **👆 Interactive Touch & Swipe Control**: Tap anywhere on the live screen layout or drag to swipe and scroll.
- **👑 Admin & Connected Devices Manager**: View connected devices (IP address, device type, last active time) and block/unblock unauthorized devices in real time.

---

## 🚀 Getting Started

### 1. Host Mode (Phone being controlled)
1. Launch **My Remote** on the target phone and select **This Device (Host)** tab.
2. Enable **Accessibility Service** permission.
3. Tap **Start Remote Server**. Grant the Screen Capture prompt.
4. Note the Connect URL (e.g. `http://192.168.1.50:8080`).

### 2. Controller Mode (Controlling Device / PC)
- **From another phone:** Open **Controller Mode** in the app, enter target IP (e.g. `192.168.1.50:8080`), and tap **Connect**.
- **From any browser:** Open `http://<Host-IP>:8080` in Chrome, Safari, or Firefox on laptop or tablet.

### 3. Admin Panel (Host Phone)
- Go to **Connected Devices** tab on the host phone to monitor active sessions and block/unblock IP addresses.

---

## 🛠️ Built With
- **Kotlin** & **Android SDK**
- **MediaProjection API** (Screen capture)
- **AccessibilityService API** (System navigation & touch pass-through)
- **HttpServer & MJPEG Stream**
