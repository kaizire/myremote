# GPS Location Tracking and Map View Implementation Plan

Add live GPS location tracking to the Host app and an interactive map view (using Leaflet.js inside a WebView) to the Controller app, enabling controllers to see the real-time location of the host phone.

## User Review Required

> [!IMPORTANT]
> **Location Permissions**: The Host app will request runtime location permissions (`ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION`) to track and publish its GPS coordinates to Firebase.

## Open Questions
- None. OpenStreetMap/Leaflet.js via WebView ensures a free, interactive map with zero API key configuration.

## Proposed Changes

### Core Module (`:core`)
#### [MODIFY] [FirebaseRemoteManager.kt](file:///C:/Users/Edu Gajeto/AndroidStudioProjects/myremote/core/src/main/java/com/example/myremote/core/FirebaseRemoteManager.kt)
- Add `publishLocation(roomCode, lat, lng)` to update Firestore room documents with GPS coordinates.
- Update `connectAsController` listener to return latitude, longitude, and location timestamp updates.

### Host Module (`:host`)
#### [MODIFY] [AndroidManifest.xml](file:///C:/Users/Edu Gajeto/AndroidStudioProjects/myremote/host/src/main/AndroidManifest.xml)
- Add fine and coarse location permissions.
#### [MODIFY] [RemoteScreenService.kt](file:///C:/Users/Edu Gajeto/AndroidStudioProjects/myremote/host/src/main/java/com/example/myremote/host/RemoteScreenService.kt)
- Integrate `LocationManager` to listen for GPS/Network location updates and publish them via `FirebaseRemoteManager`.
#### [MODIFY] [HostActivity.kt](file:///C:/Users/Edu Gajeto/AndroidStudioProjects/myremote/host/src/main/java/com/example/myremote/host/HostActivity.kt)
- Request runtime location permissions from the user.

### Controller Module (`:controller`)
#### [MODIFY] [activity_controller.xml](file:///C:/Users/Edu Gajeto/AndroidStudioProjects/myremote/controller/src/main/res/layout/activity_controller.xml)
- Add a Location Card with a `WebView` (for the Leaflet map) and coordinates status text view.
#### [MODIFY] [ControllerActivity.kt](file:///C:/Users/Edu Gajeto/AndroidStudioProjects/myremote/controller/src/main/java/com/example/myremote/controller/ControllerActivity.kt)
- Initialize the map WebView with an interactive OpenStreetMap/Leaflet HTML page.
- Listen for location updates from `FirebaseRemoteManager` and update the map marker in real time.

## Verification Plan

### Automated Tests
- Build all modules (`:core`, `:host`, `:controller`) via Gradle build.

### Manual Verification
- Deploy Host app and Controller app.
- Grant location permission on the Host app.
- Connect Controller app to the Host's Room Code and verify the interactive map displays the live GPS location marker.
