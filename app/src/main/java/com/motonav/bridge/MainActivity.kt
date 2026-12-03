package com.motonav.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.mappls.sdk.geojson.Point
import com.mappls.sdk.maps.MapView
import com.mappls.sdk.maps.Mappls
import com.mappls.sdk.maps.MapplsMap
import com.mappls.sdk.maps.OnMapReadyCallback
import com.mappls.sdk.maps.Style
import com.mappls.sdk.maps.annotations.Marker
import com.mappls.sdk.maps.annotations.MarkerOptions
import com.mappls.sdk.maps.annotations.Polyline
import com.mappls.sdk.maps.annotations.PolylineOptions
import com.mappls.sdk.maps.camera.CameraPosition
import com.mappls.sdk.maps.camera.CameraUpdateFactory
import com.mappls.sdk.maps.geometry.LatLng
import com.mappls.sdk.maps.geometry.LatLngBounds
import com.mappls.sdk.maps.location.LocationComponentActivationOptions
import com.mappls.sdk.maps.location.modes.CameraMode
import com.mappls.sdk.maps.location.modes.RenderMode
import com.mappls.sdk.services.api.autosuggest.MapplsAutoSuggest
import com.mappls.sdk.services.api.autosuggest.MapplsAutosuggestManager
import com.mappls.sdk.services.api.nearby.MapplsNearby
import com.mappls.sdk.services.api.nearby.MapplsNearbyManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

class MainActivity : AppCompatActivity(), OnMapReadyCallback {

    private lateinit var mapView: MapView
    private var mapplsMap: MapplsMap? = null
    private var activePolyline: Polyline? = null
    private var destMarker: Marker? = null
    private val poiMarkers = mutableListOf<Marker>()

    private var isDarkStyle = false
    private var is3DTilt = true
    private var autoFollow = true
    private var initialCentered = false
    private var lastPolyStr = ""

    private lateinit var overlayWebView: WebView
    private val handler = Handler(Looper.getMainLooper())
    private var pageLoaded = false

    private val gpxPickerLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            try {
                val content = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                if (content.isNotBlank()) {
                    MotoNavBridgeService.instance?.importGpxTrack(content)
                }
            } catch (_: Exception) {}
        }
    }

    inner class MotoBridgeJS {
        @JavascriptInterface
        fun searchPlaces(query: String): String {
            val q = query.trim()
            if (q.length < 2) return "[]"
            val lat = if (MotoNavBridgeService.liveLat != 0.0) MotoNavBridgeService.liveLat else 22.5726
            val lon = if (MotoNavBridgeService.liveLon != 0.0) MotoNavBridgeService.liveLon else 88.3639

            try {
                val request = MapplsAutoSuggest.builder()
                    .query(q)
                    .setLocation(lat, lon)
                    .build()
                val response = MapplsAutosuggestManager.newInstance(request).executeCall()
                val list = response?.body()?.suggestedLocations
                if (!list.isNullOrEmpty()) {
                    val out = JSONArray()
                    for (item in list.take(12)) {
                        val pLat = item.latitude ?: continue
                        val pLon = item.longitude ?: continue
                        out.put(JSONObject().apply {
                            put("name", item.placeName ?: q)
                            put("sub", item.placeAddress ?: "")
                            put("lat", pLat)
                            put("lon", pLon)
                            put("eLoc", item.mapplsPin ?: "")
                        })
                    }
                    if (out.length() > 0) return out.toString()
                }
            } catch (_: Throwable) {}

            return MotoNavBridgeService.instance?.searchSuggestionsNative(q) ?: "[]"
        }

        @JavascriptInterface
        fun searchNearbyCategory(keyword: String, title: String) {
            val lat = if (MotoNavBridgeService.liveLat != 0.0) MotoNavBridgeService.liveLat else 22.5726
            val lon = if (MotoNavBridgeService.liveLon != 0.0) MotoNavBridgeService.liveLon else 88.3639

            Thread {
                val results = JSONArray()
                try {
                    val req = MapplsNearby.builder()
                        .setLocation(lat, lon)
                        .keyword(keyword)
                        .radius(5000)
                        .build()
                    val resp = MapplsNearbyManager.newInstance(req).executeCall()
                    val locations = resp?.body()?.suggestedLocations
                    if (!locations.isNullOrEmpty()) {
                        for (loc in locations.take(6)) {
                            val pLat = loc.latitude ?: continue
                            val pLon = loc.longitude ?: continue
                            val distM = loc.distance ?: 0L
                            val distStr = if (distM >= 1000) String.format(Locale.US, "%.1f km", distM / 1000.0) else "${distM} m"
                            results.put(JSONObject().apply {
                                put("name", loc.placeName ?: title)
                                put("sub", loc.placeAddress ?: "")
                                put("dist", distStr)
                                put("lat", pLat)
                                put("lon", pLon)
                            })
                        }
                    }
                } catch (_: Throwable) {}

                runOnUiThread {
                    if (results.length() > 0) {
                        showNearbyPinsOnMap(results)
                        val js = "window.showNearbySheet(" + JSONObject.quote(title) + ", " + results.toString() + ");"
                        overlayWebView.evaluateJavascript(js, null)
                    } else {
                        if (keyword.equals("petrol pump", true)) {
                            MotoNavBridgeService.instance?.findNearestPetrolPump(autoStart = false)
                        } else {
                            MotoNavBridgeService.instance?.findNearestAtm(autoStart = false)
                        }
                    }
                }
            }.start()
        }

        @JavascriptInterface
        fun planRoute(fromText: String, toText: String) {
            ContextCompat.startForegroundService(this@MainActivity, Intent(this@MainActivity, MotoNavBridgeService::class.java))
            MotoNavBridgeService.instance?.planFromToRoute(fromText, toText)
        }

        @JavascriptInterface
        fun routeToPin(lat: Double, lon: Double, label: String) {
            ContextCompat.startForegroundService(this@MainActivity, Intent(this@MainActivity, MotoNavBridgeService::class.java))
            MotoNavBridgeService.instance?.routeToCoordinates(lat, lon, label, autoStart = false)
            runOnUiThread {
                clearPoiMarkers()
                updateDestPin(LatLng(lat, lon), label)
            }
        }

        @JavascriptInterface
        fun addStop(lat: Double, lon: Double, label: String) {
            MotoNavBridgeService.instance?.addWaypointAndRoute(lat, lon, label)
        }

        @JavascriptInterface
        fun skipStop() {
            MotoNavBridgeService.instance?.skipNextWaypoint()
        }

        @JavascriptInterface
        fun findFuel() {
            searchNearbyCategory("petrol pump", "Nearby Fuel Pumps")
        }

        @JavascriptInterface
        fun findAtm() {
            searchNearbyCategory("atm", "Nearby ATMs")
        }

        @JavascriptInterface
        fun startNav() {
            MotoNavBridgeService.instance?.startActiveNavigation()
            runOnUiThread { recenterMapCamera() }
        }

        @JavascriptInterface
        fun stopNav() {
            MotoNavBridgeService.instance?.stopBuiltInNavigation(true)
            runOnUiThread { clearRouteVisuals() }
        }

        @JavascriptInterface
        fun toggleVoice(): Boolean {
            MotoNavBridgeService.voiceEnabled = !MotoNavBridgeService.voiceEnabled
            return MotoNavBridgeService.voiceEnabled
        }

        @JavascriptInterface
        fun toggleMapTheme(): Boolean {
            isDarkStyle = !isDarkStyle
            runOnUiThread {
                val map = mapplsMap ?: return@runOnUiThread
                try {
                    map.setMapplsStyle(if (isDarkStyle) "standard-night" else "standard-day")
                } catch (_: Throwable) {}
            }
            return isDarkStyle
        }

        @JavascriptInterface
        fun toggle3DTilt(): Boolean {
            is3DTilt = !is3DTilt
            runOnUiThread {
                val map = mapplsMap ?: return@runOnUiThread
                val pos = CameraPosition.Builder()
                    .target(LatLng(MotoNavBridgeService.liveLat, MotoNavBridgeService.liveLon))
                    .zoom(if (is3DTilt) 17.0 else 15.5)
                    .tilt(if (is3DTilt) 55.0 else 0.0)
                    .bearing(if (is3DTilt) MotoNavBridgeService.liveBearing.toDouble() else 0.0)
                    .build()
                map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 450)
            }
            return is3DTilt
        }

        @JavascriptInterface
        fun recenterCamera() {
            autoFollow = true
            runOnUiThread { recenterMapCamera() }
        }

        @JavascriptInterface
        fun setMapVisible(visible: Boolean) {
            runOnUiThread {
                mapView.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            }
        }

        @JavascriptInterface
        fun resetTrip() {
            MotoNavBridgeService.instance?.resetTripStats()
        }

        @JavascriptInterface
        fun savePlace(slot: String, lat: Double, lon: Double, label: String) {
            val sp = getSharedPreferences(MotoNavBridgeService.PREFS_NAME, Context.MODE_PRIVATE)
            val obj = JSONObject().apply {
                put("lat", lat)
                put("lon", lon)
                put("label", label)
            }
            sp.edit().putString("place_$slot", obj.toString()).apply()
        }

        @JavascriptInterface
        fun getSavedPlaces(): String {
            val sp = getSharedPreferences(MotoNavBridgeService.PREFS_NAME, Context.MODE_PRIVATE)
            val res = JSONObject()
            for (slot in listOf("Home", "Work", "Garage")) {
                val raw = sp.getString("place_$slot", "") ?: ""
                if (raw.isNotEmpty()) res.put(slot, JSONObject(raw))
            }
            return res.toString()
        }

        @JavascriptInterface
        fun getSelectedPin(): String {
            val obj = JSONObject().apply {
                put("lat", MotoNavBridgeService.selectedPinLat)
                put("lon", MotoNavBridgeService.selectedPinLon)
                put("label", MotoNavBridgeService.selectedPinLabel)
            }
            return obj.toString()
        }

        @JavascriptInterface
        fun saveSettings(limit: Int, nightMode: Int, is24h: Boolean, skinIdx: Int) {
            MotoNavBridgeService.instance?.saveSettings(limit, nightMode, is24h, skinIdx)
        }

        @JavascriptInterface
        fun saveServiceDetails(cInt: Int, cDone: Double, oInt: Int, oDone: Double, fInt: Int, fDone: Double) {
            MotoNavBridgeService.instance?.saveServiceConfig(cInt, cDone, oInt, oDone, fInt, fDone)
        }

        @JavascriptInterface
        fun getRideHistory(): String {
            val sp = getSharedPreferences(MotoNavBridgeService.PREFS_NAME, Context.MODE_PRIVATE)
            return sp.getString("rideHistory", "[]") ?: "[]"
        }

        @JavascriptInterface
        fun exportGpx(rideId: Long) {
            val sp = getSharedPreferences(MotoNavBridgeService.PREFS_NAME, Context.MODE_PRIVATE)
            val arr = JSONArray(sp.getString("rideHistory", "[]"))
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                if (item.optLong("id") == rideId) {
                    val gpx = item.optString("gpx", "")
                    val title = item.optString("title", "MotoNav Ride")
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "application/gpx+xml"
                        putExtra(Intent.EXTRA_SUBJECT, "$title.gpx")
                        putExtra(Intent.EXTRA_TEXT, gpx)
                    }
                    startActivity(Intent.createChooser(share, "Export GPX Track"))
                    break
                }
            }
        }

        @JavascriptInterface
        fun importGpx() {
            runOnUiThread { gpxPickerLauncher.launch("*/*") }
        }

        @JavascriptInterface
        fun shareSosWhatsApp() {
            val lat = MotoNavBridgeService.liveLat
            val lon = MotoNavBridgeService.liveLon
            val msg = "SOS / Live Bike Location from MotoNav: https://maps.google.com/?q=$lat,$lon"
            val url = "https://api.whatsapp.com/send?text=" + URLEncoder.encode(msg, "UTF-8")
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: Exception) {
                val fallback = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, msg)
                }
                startActivity(Intent.createChooser(fallback, "Share Live Location"))
            }
        }

        @JavascriptInterface
        fun grantPermissions() {
            runOnUiThread { requestAllPermissions() }
        }

        @JavascriptInterface
        fun openNotificationAccess() {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        @JavascriptInterface
        fun scanBleDevices() {
            ContextCompat.startForegroundService(this@MainActivity, Intent(this@MainActivity, MotoNavBridgeService::class.java))
            MotoNavBridgeService.instance?.startBleScan(clearOld = true)
        }

        @JavascriptInterface
        fun connectBleDevice(address: String) {
            MotoNavBridgeService.instance?.connectToDeviceAddress(address)
        }

        @JavascriptInterface
        fun disconnectBleDevice() {
            MotoNavBridgeService.instance?.disconnectBleDevice()
        }

        @JavascriptInterface
        fun forgetSavedBle() {
            MotoNavBridgeService.instance?.forgetSavedBleDevice()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Mappls.getInstance(applicationContext)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0B0E14"))
        }

        mapView = MapView(this)
        root.addView(
            mapView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        overlayWebView = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    pageLoaded = true
                }
            }
            addJavascriptInterface(MotoBridgeJS(), "AndroidBridge")
        }
        root.addView(
            overlayWebView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(root)
        mapView.onCreate(savedInstanceState)
        mapView.getMapAsync(this)

        overlayWebView.loadDataWithBaseURL("https://localhost/", buildMapplsStyleUiHtml(), "text/html", "UTF-8", null)

        requestAllPermissions()
        ContextCompat.startForegroundService(this, Intent(this, MotoNavBridgeService::class.java))
        handleIncomingShareIntent(intent)

        handler.post(object : Runnable {
            override fun run() {
                if (pageLoaded) {
                    val tripKm = MotoNavBridgeService.tripDistanceMeters / 1000.0
                    val movSec = MotoNavBridgeService.movingTimeSeconds
                    val avgSpd = if (movSec > 10) ((tripKm / (movSec / 3600.0))).toInt() else 0
                    val mins = movSec / 60
                    val secs = movSec % 60

                    val payload = JSONObject().apply {
                        put("ble", MotoNavBridgeService.statusText)
                        put("bleDevices", JSONArray(MotoNavBridgeService.discoveredDevices.values).toString())
                        put("connectedAddr", MotoNavBridgeService.connectedDeviceAddress)
                        put("savedAddr", MotoNavBridgeService.savedBleAddress)
                        put("lastJson", MotoNavBridgeService.lastSentJson)
                        put("navStatus", MotoNavBridgeService.navStatusText)
                        put("routeTitle", MotoNavBridgeService.routeSummaryTitle)
                        put("active", MotoNavBridgeService.isRouteActive)
                        put("preview", MotoNavBridgeService.isRoutePreview)
                        put("turn", MotoNavBridgeService.nextTurnBanner)
                        put("eta", MotoNavBridgeService.etaSummary)
                        put("lat", MotoNavBridgeService.liveLat)
                        put("lon", MotoNavBridgeService.liveLon)
                        put("bearing", MotoNavBridgeService.liveBearing)
                        put("hasGps", MotoNavBridgeService.hasRealGps)
                        put("alt", MotoNavBridgeService.liveAltMeters)
                        put("acc", MotoNavBridgeService.liveAccuracyMeters)
                        put("speed", MotoNavBridgeService.liveSpeedKmh)
                        put("speedLimit", MotoNavBridgeService.speedLimitKmh)
                        put("night", MotoNavBridgeService.instance?.isNightActive() ?: false)
                        put("clock24h", MotoNavBridgeService.clock24h)
                        put("skinIdx", MotoNavBridgeService.clusterSkinIdx)
                        put("weather", MotoNavBridgeService.weatherSummary)
                        put("cInt", MotoNavBridgeService.chainIntervalKm)
                        put("cDone", MotoNavBridgeService.chainDoneKm.toInt())
                        put("oInt", MotoNavBridgeService.oilIntervalKm)
                        put("oDone", MotoNavBridgeService.oilDoneKm.toInt())
                        put("fInt", MotoNavBridgeService.filterIntervalKm)
                        put("fDone", MotoNavBridgeService.filterDoneKm.toInt())
                        put("media", MotoNavBridgeService.mediaTitle)
                        put("maxSpeed", MotoNavBridgeService.maxSpeedKmh)
                        put("avgSpeed", avgSpd)
                        put("tripKm", String.format(Locale.US, "%.2f", tripKm))
                        put("moveTime", String.format(Locale.US, "%02d:%02d", mins, secs))
                        put("voice", MotoNavBridgeService.voiceEnabled)
                        put("steps", MotoNavBridgeService.stepsListJson)
                        put("waypoints", MotoNavBridgeService.waypointsListJson)
                    }
                    overlayWebView.evaluateJavascript("window.updateTelemetry(" + payload.toString() + ");", null)
                    syncNativeMapWithTelemetry()
                }
                handler.postDelayed(this, 900L)
            }
        })
    }

    override fun onMapReady(map: MapplsMap) {
        this.mapplsMap = map

        map.cameraPosition = CameraPosition.Builder()
            .target(LatLng(22.5726, 88.3639))
            .zoom(15.5)
            .tilt(55.0)
            .build()

        map.uiSettings?.apply {
            isCompassEnabled = false
            isLogoEnabled = true
        }

        map.addOnCameraMoveStartedListener { reason ->
            if (reason == MapplsMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                autoFollow = false
                overlayWebView.evaluateJavascript("window.setFollowActive(false);", null)
            }
        }

        map.addOnMapClickListener { point ->
            clearPoiMarkers()
            updateDestPin(point, "Pinned Location")
            MotoNavBridgeService.instance?.routeToCoordinates(point.latitude, point.longitude, "Pinned Location", autoStart = false)
            true
        }

        map.getStyle { style ->
            enableLocationPuck(style)
        }
    }

    override fun onMapError(errorCode: Int, errorMessage: String?) {
        Toast.makeText(this, "Mappls ($errorCode): $errorMessage", Toast.LENGTH_LONG).show()
    }

    @SuppressLint("MissingPermission")
    private fun enableLocationPuck(style: Style) {
        val map = mapplsMap ?: return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return

        val options = LocationComponentActivationOptions.builder(this, style)
            .useDefaultLocationEngine(true)
            .build()

        map.locationComponent.apply {
            activateLocationComponent(options)
            isLocationComponentEnabled = true
            cameraMode = CameraMode.TRACKING_GPS
            renderMode = RenderMode.GPS
        }
    }

    private fun clearPoiMarkers() {
        val map = mapplsMap ?: return
        for (m in poiMarkers) {
            map.removeMarker(m)
        }
        poiMarkers.clear()
    }

    private fun showNearbyPinsOnMap(results: JSONArray) {
        val map = mapplsMap ?: return
        clearPoiMarkers()
        val bounds = LatLngBounds.Builder()
        var added = 0
        if (MotoNavBridgeService.liveLat != 0.0 && MotoNavBridgeService.liveLon != 0.0) {
            bounds.include(LatLng(MotoNavBridgeService.liveLat, MotoNavBridgeService.liveLon))
            added++
        }
        for (i in 0 until results.length()) {
            val item = results.getJSONObject(i)
            val ll = LatLng(item.getDouble("lat"), item.getDouble("lon"))
            val marker = map.addMarker(
                MarkerOptions()
                    .position(ll)
                    .title(item.optString("name"))
                    .snippet(item.optString("dist"))
            )
            poiMarkers.add(marker)
            bounds.include(ll)
            added++
        }
        if (added >= 2) {
            autoFollow = false
            overlayWebView.evaluateJavascript("window.setFollowActive(false);", null)
            map.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), 120, 260, 120, 280), 750)
        }
    }

    private fun updateDestPin(point: LatLng, label: String) {
        val map = mapplsMap ?: return
        destMarker?.let { map.removeMarker(it) }
        destMarker = map.addMarker(
            MarkerOptions()
                .position(point)
                .title(label)
        )
    }

    private fun clearRouteVisuals() {
        val map = mapplsMap ?: return
        activePolyline?.let { map.removePolyline(it) }
        activePolyline = null
        destMarker?.let { map.removeMarker(it) }
        destMarker = null
        clearPoiMarkers()
        lastPolyStr = ""
    }

    private fun recenterMapCamera() {
        val map = mapplsMap ?: return
        val lat = MotoNavBridgeService.liveLat
        val lon = MotoNavBridgeService.liveLon
        if (lat == 0.0 && lon == 0.0) return

        val pos = CameraPosition.Builder()
            .target(LatLng(lat, lon))
            .zoom(if (MotoNavBridgeService.isRouteActive) 17.2 else 16.2)
            .tilt(if (is3DTilt) 55.0 else 0.0)
            .bearing(if (is3DTilt) MotoNavBridgeService.liveBearing.toDouble() else 0.0)
            .build()
        map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 600)
    }

    private fun syncNativeMapWithTelemetry() {
        val map = mapplsMap ?: return
        val lat = MotoNavBridgeService.liveLat
        val lon = MotoNavBridgeService.liveLon

        if (MotoNavBridgeService.hasRealGps && lat != 0.0 && lon != 0.0) {
            if (!initialCentered) {
                initialCentered = true
                recenterMapCamera()
            } else if (autoFollow) {
                recenterMapCamera()
            }
        }

        val polyJson = MotoNavBridgeService.activeRoutePolylineJson
        if (polyJson.isNotEmpty() && polyJson != lastPolyStr) {
            try {
                val arr = JSONArray(polyJson)
                if (arr.length() > 1) {
                    val pts = ArrayList<LatLng>(arr.length())
                    val boundsBuilder = LatLngBounds.Builder()
                    for (i in 0 until arr.length()) {
                        val pair = arr.getJSONArray(i)
                        val ll = LatLng(pair.getDouble(0), pair.getDouble(1))
                        pts.add(ll)
                        boundsBuilder.include(ll)
                    }
                    activePolyline?.let { map.removePolyline(it) }
                    activePolyline = map.addPolyline(
                        PolylineOptions()
                            .addAll(pts)
                            .color(Color.parseColor("#00A8E8"))
                            .width(8f)
                    )
                    updateDestPin(pts.last(), MotoNavBridgeService.routeSummaryTitle.ifBlank { "Destination" })
                    lastPolyStr = polyJson
                    autoFollow = false
                    overlayWebView.evaluateJavascript("window.setFollowActive(false);", null)
                    map.animateCamera(CameraUpdateFactory.newLatLngBounds(boundsBuilder.build(), 120, 260, 120, 250), 800)
                } else if (arr.length() == 0) {
                    clearRouteVisuals()
                }
            } catch (_: Exception) {}
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val cleanQuery = sharedText.lines()
                .firstOrNull { it.isNotBlank() && !it.startsWith("http") }
                ?.trim() ?: sharedText
            handler.postDelayed({
                MotoNavBridgeService.instance?.planFromToRoute("My Location", cleanQuery)
            }, 900L)
        }
    }

    private fun requestAllPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.SEND_SMS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 101)
    }

    override fun onStart() {
        super.onStart()
        mapView.onStart()
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
    }

    override fun onPause() {
        mapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        mapView.onStop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        mapView.onLowMemory()
    }

    override fun onDestroy() {
        mapView.onDestroy()
        super.onDestroy()
    }

    private fun buildMapplsStyleUiHtml(): String = """
<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
  <style>
    * { box-sizing: border-box; margin: 0; padding: 0; font-family: 'Roboto', system-ui, -apple-system, sans-serif; -webkit-tap-highlight-color: transparent; }
    body, html { width: 100%; height: 100%; overflow: hidden; background: transparent; color: #1E293B; }

    .tab-page { position: absolute; top: 0; left: 0; right: 0; bottom: 62px; display: none; overflow-y: auto; }
    .tab-page.active { display: block; }
    #pageMap { overflow: hidden; background: transparent; pointer-events: none; }

    .mappls-top-bar, .mappls-nav-banner, .mappls-fabs, .mappls-bottom-sheet, .nearby-sheet, .steps-drawer {
      pointer-events: auto;
    }

    /* MAPPLS-STYLE CLEAN FLOATING SEARCH CAPSULE */
    .mappls-top-bar {
      position: absolute; top: 12px; left: 12px; right: 12px; z-index: 12;
      display: flex; flex-direction: column; gap: 8px;
    }
    .mappls-search-box {
      background: #FFFFFF; border-radius: 16px;
      padding: 6px 10px 6px 14px; display: flex; align-items: center; gap: 8px;
      box-shadow: 0 6px 22px rgba(15, 23, 42, 0.22);
      border: 1px solid #E2E8F0;
    }
    .mappls-brand-dot {
      width: 26px; height: 26px; border-radius: 8px;
      background: linear-gradient(135deg, #00A8E8, #0077B6);
      color: #FFF; font-weight: 900; font-size: 13px;
      display: flex; align-items: center; justify-content: center; flex-shrink: 0;
    }
    .mappls-search-box input {
      flex: 1; background: transparent; border: none; outline: none;
      color: #0F172A; font-size: 14.5px; font-weight: 600; padding: 7px 2px;
    }
    .mappls-search-box input::placeholder { color: #64748B; font-weight: 500; }
    .clear-search-btn {
      display: none; background: #F1F5F9; color: #475569; border: none;
      border-radius: 50%; width: 24px; height: 24px; font-size: 12px; font-weight: 800;
    }
    .mappls-go-btn {
      background: #00A8E8; color: #FFF; border: none; border-radius: 12px;
      padding: 8px 14px; font-size: 12px; font-weight: 900; letter-spacing: 0.3px;
    }
    .mappls-dir-btn {
      background: #E0F2FE; color: #0284C7; border: none; border-radius: 12px;
      width: 34px; height: 34px; font-size: 16px; font-weight: 900;
    }

    /* ONE-TAP MAPPLS QUICK CATEGORY PILLS (FUEL, ATM, HOME, GPX, SOS) */
    .quick-pills-row { display: flex; gap: 7px; overflow-x: auto; padding: 2px 1px; }
    .quick-pills-row::-webkit-scrollbar { display: none; }
    .m-pill {
      background: #FFFFFF; border: 1px solid #E2E8F0; color: #1E293B;
      border-radius: 99px; padding: 7px 13px; font-size: 12px; font-weight: 800;
      white-space: nowrap; box-shadow: 0 3px 10px rgba(15, 23, 42, 0.14);
      display: flex; align-items: center; gap: 5px;
    }
    .m-pill.fuel { border-color: #FB923C; color: #C2410C; background: #FFF7ED; }
    .m-pill.atm { border-color: #38BDF8; color: #0369A1; background: #F0F9FF; }
    .m-pill.home { border-color: #4ADE80; color: #15803D; background: #F0FDF4; }
    .m-pill.sos { border-color: #F87171; color: #B91C1C; background: #FEF2F2; }

    /* FROM - TO ROUTE CARD */
    .from-to-card {
      display: none; flex-direction: column; gap: 8px;
      background: #FFFFFF; border: 1px solid #CBD5E1; border-radius: 18px;
      padding: 12px; box-shadow: 0 10px 28px rgba(15, 23, 42, 0.25);
    }
    .ft-row { display: flex; align-items: center; gap: 8px; }
    .ft-dot-a { width: 10px; height: 10px; border-radius: 50%; border: 3px solid #00A8E8; }
    .ft-dot-b { width: 10px; height: 10px; border-radius: 50%; background: #F97316; }
    .from-to-card input {
      flex: 1; background: #F8FAFC; border: 1px solid #CBD5E1; border-radius: 10px;
      color: #0F172A; font-size: 13.5px; font-weight: 600; padding: 8px 10px; outline: none;
    }

    /* MAPPLS AUTOSUGGEST DROPDOWN */
    .suggestions-box {
      display: none; flex-direction: column; background: #FFFFFF;
      border: 1px solid #E2E8F0; border-radius: 16px; overflow: hidden;
      max-height: 290px; overflow-y: auto;
      box-shadow: 0 12px 30px rgba(15, 23, 42, 0.25);
    }
    .sug-item {
      padding: 11px 14px; border-bottom: 1px solid #F1F5F9; font-size: 13.5px; color: #0F172A;
      display: flex; justify-content: space-between; align-items: center; gap: 8px;
    }
    .sug-sub { font-size: 11.5px; color: #64748B; margin-top: 2px; }
    .sug-stop-btn {
      background: #EFF6FF; color: #1D4ED8; border: 1px solid #BFDBFE; border-radius: 8px;
      padding: 5px 9px; font-size: 11px; font-weight: 800; white-space: nowrap;
    }

    /* TURN-BY-TURN GREEN HEADER */
    .mappls-nav-banner {
      display: none; position: absolute; top: 12px; left: 12px; right: 12px; z-index: 15;
      background: linear-gradient(135deg, #059669, #10B981); border-radius: 18px; padding: 13px 16px;
      box-shadow: 0 8px 24px rgba(5, 150, 105, 0.45); align-items: center; gap: 12px; color: #FFF;
    }
    .nav-turn-info { flex: 1; overflow: hidden; }
    .nav-turn-dist { font-size: 23px; font-weight: 900; line-height: 1.05; }
    .nav-turn-road { font-size: 14px; font-weight: 700; color: #ECFDF5; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; margin-top: 2px; }
    .btn-skip-wp {
      background: rgba(0,0,0,0.22); color: #FFF; border: 1px solid rgba(255,255,255,0.45);
      border-radius: 12px; padding: 6px 10px; font-size: 11px; font-weight: 800;
    }

    /* RIGHT-SIDE MAPPLS FLOATING ACTION BUTTONS */
    .mappls-fabs {
      position: absolute; right: 12px; top: 135px; z-index: 11;
      display: flex; flex-direction: column; gap: 9px;
    }
    .m-fab {
      width: 44px; height: 44px; border-radius: 14px;
      background: #FFFFFF; border: 1px solid #E2E8F0; color: #1E293B;
      font-size: 18px; display: flex; align-items: center; justify-content: center;
      box-shadow: 0 4px 14px rgba(15, 23, 42, 0.18);
    }
    .m-fab.active { background: #E0F2FE; color: #0284C7; border-color: #38BDF8; }

    /* LEFT CLOCK + SPEEDOMETER BADGES */
    .map-clock-card {
      position: absolute; left: 12px; bottom: 162px; z-index: 11;
      background: rgba(15, 23, 42, 0.9);
      border: 1.5px solid #38BDF8;
      border-radius: 14px; padding: 7px 11px; color: #FFF;
      box-shadow: 0 6px 16px rgba(0,0,0,0.35);
    }
    .mc-time { font-size: 18px; font-weight: 900; line-height: 1; }
    .mc-time span { color: #38BDF8; }
    .mc-date { font-size: 9.5px; font-weight: 800; color: #BAE6FD; margin-top: 3px; }

    .mappls-speed-circle {
      position: absolute; left: 12px; bottom: 94px; z-index: 11;
      width: 58px; height: 58px; border-radius: 50%;
      background: #FFFFFF; border: 4px solid #00A8E8;
      display: flex; flex-direction: column; align-items: center; justify-content: center;
      box-shadow: 0 6px 16px rgba(15, 23, 42, 0.25);
    }
    .mappls-speed-circle.overspeed { border-color: #DC2626; background: #FEF2F2; }
    .spd-num { font-size: 20px; font-weight: 900; color: #0F172A; line-height: 1; }
    .spd-lbl { font-size: 9px; font-weight: 800; color: #64748B; }

    /* MAPPLS BOTTOM ROUTE / STATUS SHEET */
    .mappls-bottom-sheet {
      position: absolute; bottom: 10px; left: 12px; right: 12px; z-index: 12;
      background: #FFFFFF; border: 1px solid #E2E8F0; border-radius: 20px;
      padding: 13px 15px; display: flex; align-items: center; justify-content: space-between;
      box-shadow: 0 -4px 24px rgba(15, 23, 42, 0.18);
    }
    .eta-main { font-size: 17px; font-weight: 900; color: #059669; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .eta-sub { font-size: 11.5px; color: #475569; font-weight: 600; margin-top: 2px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .btn-start-nav {
      background: #00A8E8; color: #FFF; border: none; border-radius: 12px;
      padding: 10px 16px; font-size: 13px; font-weight: 900; margin-right: 6px;
    }
    .btn-exit-nav {
      background: #EF4444; color: #FFF; border: none; border-radius: 12px;
      padding: 10px 14px; font-size: 13px; font-weight: 900;
    }
    .btn-steps-nav {
      background: #E0F2FE; color: #0284C7; border: none; border-radius: 12px;
      padding: 10px 12px; font-size: 12px; font-weight: 800; margin-right: 6px;
    }

    /* NEARBY FUEL / ATM PICKER SHEET */
    .nearby-sheet {
      display: none; position: absolute; left: 12px; right: 12px; bottom: 10px; z-index: 22;
      background: #FFFFFF; border: 1px solid #CBD5E1; border-radius: 22px; padding: 14px;
      max-height: 52%; flex-direction: column;
      box-shadow: 0 -8px 30px rgba(15, 23, 42, 0.28);
    }
    .nearby-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px; }
    .nearby-list { overflow-y: auto; display: flex; flex-direction: column; gap: 8px; }
    .nearby-row {
      background: #F8FAFC; border: 1px solid #E2E8F0; border-radius: 14px; padding: 10px 12px;
      display: flex; justify-content: space-between; align-items: center; gap: 10px;
    }

    .steps-drawer {
      position: absolute; inset: 12px; z-index: 25; background: #FFFFFF; color: #0F172A;
      border: 1px solid #CBD5E1; border-radius: 20px; padding: 16px;
      display: none; flex-direction: column;
    }
    .steps-header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; }
    .steps-list { flex: 1; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; }
    .step-item { background: #F1F5F9; padding: 11px 12px; border-radius: 12px; display: flex; justify-content: space-between; font-size: 13px; }

    /* TAB 2 & TAB 3 DARK RIDER TELEMETRY & HUD SETUP */
    .pad-page { padding: 16px; background: #0F172A; color: #F8FAFC; }
    .page-title { font-size: 20px; font-weight: 900; color: #38BDF8; margin-bottom: 12px; }
    .hero-speed {
      background: #1E293B; border: 1px solid #334155; border-radius: 20px;
      padding: 16px; text-align: center; margin-bottom: 12px;
    }
    .hero-num { font-size: 52px; font-weight: 900; color: #4ADE80; line-height: 1; }
    .hero-lbl { font-size: 11px; font-weight: 800; color: #94A3B8; margin-top: 4px; }
    .stats-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-bottom: 14px; }
    .stat-card { background: #1E293B; border: 1px solid #334155; border-radius: 14px; padding: 12px; }
    .sc-val { font-size: 18px; font-weight: 900; color: #FFFFFF; }
    .sc-lbl { font-size: 10px; color: #94A3B8; font-weight: 700; margin-top: 2px; }

    .ride-card {
      background: #1E293B; border: 1px solid #334155; border-radius: 14px; padding: 12px;
      margin-bottom: 8px; display: flex; justify-content: space-between; align-items: center;
    }
    .gpx-btn {
      background: #0F172A; color: #38BDF8; border: 1px solid #38BDF8; border-radius: 8px;
      padding: 6px 10px; font-size: 11px; font-weight: 800;
    }

    .setup-card { background: #1E293B; border: 1px solid #334155; border-radius: 16px; padding: 14px; margin-bottom: 10px; }
    .srv-form-row { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 8px; font-size: 12px; }
    .srv-form-row input {
      width: 74px; background: #0F172A; border: 1px solid #475569; color: #FFF;
      border-radius: 8px; padding: 6px 8px; font-size: 12px; text-align: right;
    }
    .skin-grid { display: grid; grid-template-columns: 1fr 1fr 1fr; gap: 6px; margin-top: 8px; }
    .skin-btn {
      background: #0F172A; border: 1.5px solid #475569; color: #E2E8F0;
      border-radius: 10px; padding: 8px 4px; font-size: 11px; font-weight: 800; text-align: center;
    }
    .skin-btn.active { border-color: #38BDF8; background: #0C4A6E; color: #38BDF8; }
    .dark-chip {
      background: #0F172A; border: 1px solid #475569; color: #E2E8F0;
      border-radius: 99px; padding: 6px 11px; font-size: 11px; font-weight: 800;
    }
    .dark-chip.active { border-color: #38BDF8; color: #38BDF8; background: #0C4A6E; }

    .full-btn {
      width: 100%; background: #1E293B; border: 1px solid #334155; color: #F8FAFC;
      padding: 12px; border-radius: 12px; font-size: 13px; font-weight: 800; margin-bottom: 8px; text-align: left;
    }
    .full-btn.blue { background: #00A8E8; border-color: #00A8E8; color: #FFF; }
    .json-box { font-family: monospace; font-size: 10px; color: #38BDF8; background: #0F172A; padding: 8px; border-radius: 8px; word-break: break-all; margin-top: 6px; }

    .bottom-nav {
      position: fixed; bottom: 0; left: 0; right: 0; height: 62px; z-index: 30;
      background: #FFFFFF; border-top: 1px solid #E2E8F0; display: flex;
    }
    .nav-item {
      flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center;
      gap: 2px; color: #64748B; font-size: 11.5px; font-weight: 800; border: none; background: transparent;
    }
    .nav-item.active { color: #00A8E8; }
    .nav-icon { font-size: 19px; }
  </style>
</head>
<body>

  <!-- TAB 1: MAPPLS-STYLE EXPLORE, AUTOSUGGEST & ONE-TAP FUEL / ATM -->
  <div id="pageMap" class="tab-page active">
    <div class="mappls-top-bar" id="idleSearchWrap">
      <div class="mappls-search-box" id="quickSearchPill">
        <div class="mappls-brand-dot">M</div>
        <input id="quickDestBox" type="text" placeholder="Search Mappls places, PIN, eLoc..." oninput="onTypeSearch(this.value)" />
        <button class="clear-search-btn" id="clearSearchBtn" onclick="clearSearchInput()">✕</button>
        <button class="mappls-go-btn" onclick="startQuickSearch()">GO</button>
        <button class="mappls-dir-btn" onclick="toggleFromToCard(true)" title="Directions">↱</button>
      </div>

      <div class="from-to-card" id="fromToCard">
        <div class="ft-row">
          <div class="ft-dot-a"></div>
          <input id="fromBox" type="text" value="My Location" placeholder="Starting point" />
          <button class="mappls-dir-btn" onclick="toggleFromToCard(false)">✕</button>
        </div>
        <div class="ft-row">
          <div class="ft-dot-b"></div>
          <input id="toBox" type="text" placeholder="Choose destination" oninput="onTypeSearch(this.value)" />
          <button class="mappls-go-btn" onclick="startFromTo()">ROUTE</button>
        </div>
      </div>

      <div class="quick-pills-row">
        <button class="m-pill fuel" onclick="AndroidBridge.findFuel()">⛽ Petrol Pump</button>
        <button class="m-pill atm" onclick="AndroidBridge.findAtm()">🏧 ATM</button>
        <button class="m-pill home" onclick="goHomeLocation()">🏠 Home</button>
        <button class="m-pill" onclick="setHomeLocation()">📌 Set Home</button>
        <button class="m-pill" onclick="AndroidBridge.importGpx()">📂 GPX</button>
        <button class="m-pill sos" onclick="AndroidBridge.shareSosWhatsApp()">🆘 SOS</button>
      </div>

      <div class="suggestions-box" id="sugBox"></div>
    </div>

    <div class="mappls-nav-banner" id="activeTurnBanner">
      <div style="font-size:28px;">⬆️</div>
      <div class="nav-turn-info" onclick="openStepsDrawer()">
        <div class="nav-turn-dist" id="bannerDist">200 m</div>
        <div class="nav-turn-road" id="bannerRoad">Following Mappls Route</div>
      </div>
      <button class="btn-skip-wp" id="skipWpBtn" style="display:none;" onclick="AndroidBridge.skipStop()">Skip Stop</button>
    </div>

    <div class="mappls-fabs">
      <button class="m-fab" id="themeFab" onclick="toggleMapTheme()" title="Day / Night Map">🌓</button>
      <button class="m-fab active" id="tiltBtn" onclick="toggle3DTilt()" title="3D Tilt">🧭</button>
      <button class="m-fab active" id="followBtn" onclick="recenterCamera()" title="My Location">🎯</button>
      <button class="m-fab active" id="voiceBtn" onclick="toggleVoice()" title="Voice">🔊</button>
    </div>

    <div class="map-clock-card">
      <div class="mc-time" id="mapClockTime">--<span>:</span>--</div>
      <div class="mc-date" id="mapClockDate">MAPPLS • --°C</div>
    </div>

    <div class="mappls-speed-circle" id="speedCircle">
      <div class="spd-num" id="mapSpd">0</div>
      <div class="spd-lbl">km/h</div>
    </div>

    <div class="mappls-bottom-sheet" id="mainBottomSheet">
      <div style="flex:1; overflow:hidden; padding-right:8px;">
        <div class="eta-main" id="bottomEtaMain">Mappls Ready</div>
        <div class="eta-sub" id="bottomEtaSub">Tap Petrol Pump, ATM, or search a place</div>
      </div>
      <div id="previewNavBtns" style="display:none; align-items:center;">
        <button class="btn-start-nav" onclick="AndroidBridge.startNav()">▶ Start</button>
        <button class="btn-exit-nav" onclick="AndroidBridge.stopNav()">Cancel</button>
      </div>
      <div id="activeNavBtns" style="display:none; align-items:center;">
        <button class="btn-steps-nav" onclick="openStepsDrawer()">Steps</button>
        <button class="btn-exit-nav" onclick="AndroidBridge.stopNav()">End</button>
      </div>
    </div>

    <!-- NEARBY FUEL / ATM RESULTS SHEET -->
    <div class="nearby-sheet" id="nearbySheet">
      <div class="nearby-head">
        <b style="font-size:15px; color:#0F172A;" id="nearbyTitle">Nearby Results</b>
        <button class="btn-exit-nav" style="padding:5px 10px; font-size:11px;" onclick="closeNearbySheet()">Close</button>
      </div>
      <div class="nearby-list" id="nearbyList"></div>
    </div>

    <div class="steps-drawer" id="stepsDrawer">
      <div class="steps-header">
        <h3 style="color:#00A8E8;">Turn-by-Turn Directions</h3>
        <button class="btn-exit-nav" onclick="closeStepsDrawer()">Close</button>
      </div>
      <div class="steps-list" id="stepsList">
        <div style="color:#64748B; font-size:13px;">Start navigation to see turn steps.</div>
      </div>
    </div>
  </div>

  <!-- TAB 2: TELEMETRY & GPX -->
  <div id="pageStats" class="tab-page pad-page">
    <div class="page-title">Ride Telemetry & GPX Log</div>
    <div class="hero-speed">
      <div class="hero-num" id="statBigSpd">0</div>
      <div class="hero-lbl">CURRENT SPEED (KM/H)</div>
    </div>
    <div class="stats-grid">
      <div class="stat-card"><div class="sc-val" id="statTripKm">0.00 km</div><div class="sc-lbl">TRIP DISTANCE</div></div>
      <div class="stat-card"><div class="sc-val" id="statMoveTime">00:00</div><div class="sc-lbl">MOVING TIME</div></div>
      <div class="stat-card"><div class="sc-val" id="statMaxSpd">0 km/h</div><div class="sc-lbl">MAX SPEED</div></div>
      <div class="stat-card"><div class="sc-val" id="statAvgSpd">0 km/h</div><div class="sc-lbl">AVG SPEED</div></div>
      <div class="stat-card"><div class="sc-val" id="statAlt">0 m</div><div class="sc-lbl">ALTITUDE</div></div>
      <div class="stat-card"><div class="sc-val" id="statGpsAcc">-- m</div><div class="sc-lbl">GPS ACCURACY</div></div>
    </div>
    <button class="full-btn" onclick="AndroidBridge.resetTrip()" style="text-align:center; color:#F87171;">Reset Live Odometer</button>
    <div class="page-title" style="margin-top:14px; font-size:16px;">Completed Rides (GPX Export)</div>
    <div id="rideHistoryList"><div style="color:#94A3B8; font-size:12px;">Completed rides appear here automatically.</div></div>
  </div>

  <!-- TAB 3: ESP32 ROUND HUD -->
  <div id="pageHud" class="tab-page pad-page">
    <div class="page-title">ESP32 Round HUD & Pairing</div>

    <div class="setup-card">
      <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:8px;">
        <div>
          <div style="font-size:13px; font-weight:900;">Bluetooth Auto-Connect HUD</div>
          <div style="font-size:11px; color:#4ADE80;" id="hudBleText">Tap Scan to find ESP32</div>
        </div>
        <button class="mappls-go-btn" onclick="AndroidBridge.scanBleDevices()">🔍 Scan</button>
      </div>
      <div style="font-size:11px; color:#38BDF8; margin-bottom:6px;" id="savedBleInfo">Saved HUD: None</div>
      <div id="bleDeviceList" style="display:flex; flex-direction:column; gap:6px; margin-top:6px;">
        <div style="font-size:11px; color:#94A3B8;">Pair once and MotoNav will auto-connect to your saved ESP32.</div>
      </div>
      <button class="full-btn" style="margin-top:8px; margin-bottom:0; padding:8px 10px; font-size:11px; text-align:center; color:#F87171;" onclick="AndroidBridge.forgetSavedBle()">Forget Saved Bluetooth Device</button>
      <div style="font-size:11px; color:#FACC15; margin-top:8px;" id="hudMediaText">Media: None</div>
      <div class="json-box" id="hudLastJson">Last Packet: None</div>
    </div>

    <div class="setup-card">
      <div style="font-size:13px; font-weight:800;">Round HUD Cluster Skin</div>
      <div class="skin-grid" id="skinGrid">
        <button class="skin-btn active" onclick="selectSkin(0)">Pulsar Blue</button>
        <button class="skin-btn" onclick="selectSkin(1)">Beeline Gold</button>
        <button class="skin-btn" onclick="selectSkin(2)">KTM Orange</button>
        <button class="skin-btn" onclick="selectSkin(3)">Ninja Green</button>
        <button class="skin-btn" onclick="selectSkin(4)">Ducati Red</button>
        <button class="skin-btn" onclick="selectSkin(5)">Stealth White</button>
      </div>
    </div>

    <div class="setup-card">
      <div style="font-size:13px; font-weight:800; margin-bottom:8px;">Clock Format, Speed Alert & Theme</div>
      <div style="display:flex; gap:6px; margin-bottom:8px;">
        <button class="dark-chip active" id="btn12h" onclick="setClockFormat(false)">12-Hr AM/PM</button>
        <button class="dark-chip" id="btn24h" onclick="setClockFormat(true)">24-Hr</button>
      </div>
      <div style="display:flex; gap:6px; margin-bottom:8px;">
        <button class="dark-chip" onclick="setSpeedLimit(60)">Limit 60</button>
        <button class="dark-chip" onclick="setSpeedLimit(80)">Limit 80</button>
        <button class="dark-chip" onclick="setSpeedLimit(100)">Limit 100</button>
        <span style="font-size:12px; color:#38BDF8; align-self:center; margin-left:4px;" id="curLimitLbl">80 km/h</span>
      </div>
      <div style="display:flex; gap:6px;">
        <button class="dark-chip" onclick="setThemeMode(0)">Auto Sunset</button>
        <button class="dark-chip" onclick="setThemeMode(1)">Day</button>
        <button class="dark-chip" onclick="setThemeMode(2)">Night</button>
        <span style="font-size:12px; color:#4ADE80; align-self:center; margin-left:4px;" id="curThemeLbl">Auto</span>
      </div>
    </div>

    <div class="setup-card">
      <div style="font-size:13px; font-weight:800; margin-bottom:8px;">Bike Service Intervals & Done (km)</div>
      <div class="srv-form-row">
        <span>Chain Lube (Interval / Done)</span>
        <div><input id="inChainInt" type="number" value="500"> / <input id="inChainDone" type="number" value="80"></div>
      </div>
      <div class="srv-form-row">
        <span>Engine Oil (Interval / Done)</span>
        <div><input id="inOilInt" type="number" value="3000"> / <input id="inOilDone" type="number" value="550"></div>
      </div>
      <div class="srv-form-row">
        <span>Air Filter (Interval / Done)</span>
        <div><input id="inFilterInt" type="number" value="6000"> / <input id="inFilterDone" type="number" value="600"></div>
      </div>
      <button class="full-btn blue" style="text-align:center; margin-top:4px; margin-bottom:0;" onclick="applyServiceDetails()">Save & Sync Service to HUD</button>
    </div>

    <button class="full-btn" onclick="AndroidBridge.grantPermissions()">1. Grant GPS, Bluetooth & Call Permissions</button>
    <button class="full-btn" onclick="AndroidBridge.openNotificationAccess()">2. Enable WhatsApp & Media Notification Access</button>
    <button class="full-btn" onclick="AndroidBridge.shareSosWhatsApp()">3. Share Live GPS Location via WhatsApp</button>
  </div>

  <div class="bottom-nav">
    <button class="nav-item active" id="navMap" onclick="switchTab('pageMap', 'navMap')">
      <span class="nav-icon">🗺️</span><span>Mappls</span>
    </button>
    <button class="nav-item" id="navStats" onclick="switchTab('pageStats', 'navStats')">
      <span class="nav-icon">📊</span><span>Trips & GPX</span>
    </button>
    <button class="nav-item" id="navHud" onclick="switchTab('pageHud', 'navHud')">
      <span class="nav-icon">🏍️</span><span>Round HUD</span>
    </button>
  </div>

  <script>
    let curSpeedLimit = 80, curNightMode = 0, curClock24h = false, curSkinIdx = 0;
    let curWeatherStr = '--°C', srvLoadedOnce = false, lastStepsStr = "";
    let currentLat = 22.5726, currentLon = 88.3639;

    function updateMapClock() {
      const now = new Date();
      let hh = now.getHours();
      let ampm = '';
      if (!curClock24h) {
        ampm = hh >= 12 ? ' PM' : ' AM';
        hh = hh % 12;
        if (hh === 0) hh = 12;
      }
      const hhStr = String(hh).padStart(2, '0');
      const mmStr = String(now.getMinutes()).padStart(2, '0');
      document.getElementById('mapClockTime').innerHTML = hhStr + '<span>:</span>' + mmStr + '<small style="font-size:10px;color:#38BDF8;">' + ampm + '</small>';
      const datePart = now.toLocaleDateString(undefined, { weekday: 'short', day: '2-digit', month: 'short' }).toUpperCase();
      document.getElementById('mapClockDate').innerText = datePart + ' • ' + curWeatherStr;
    }
    updateMapClock();
    setInterval(updateMapClock, 1000);

    function switchTab(pageId, navId) {
      document.querySelectorAll('.tab-page').forEach(function(p) { p.classList.remove('active'); });
      document.querySelectorAll('.nav-item').forEach(function(n) { n.classList.remove('active'); });
      document.getElementById(pageId).classList.add('active');
      document.getElementById(navId).classList.add('active');
      AndroidBridge.setMapVisible(pageId === 'pageMap');
      if (pageId === 'pageStats') renderRideHistory();
    }

    window.setFollowActive = function(active) {
      document.getElementById('followBtn').classList.toggle('active', active);
    };

    function toggleMapTheme() {
      const dark = AndroidBridge.toggleMapTheme();
      document.getElementById('themeFab').classList.toggle('active', dark);
    }

    function toggle3DTilt() {
      const on = AndroidBridge.toggle3DTilt();
      document.getElementById('tiltBtn').classList.toggle('active', on);
    }

    function recenterCamera() {
      document.getElementById('followBtn').classList.add('active');
      AndroidBridge.recenterCamera();
    }

    function toggleVoice() {
      const on = AndroidBridge.toggleVoice();
      const btn = document.getElementById('voiceBtn');
      btn.innerText = on ? '🔊' : '🔇';
      btn.classList.toggle('active', on);
    }

    window.showNearbySheet = function(title, items) {
      document.getElementById('nearbyTitle').innerText = title;
      const list = document.getElementById('nearbyList');
      list.innerHTML = items.map(function(it) {
        const safeName = (it.name || title).replace(/'/g, '');
        return '<div class="nearby-row">' +
          '<div style="flex:1;overflow:hidden;">' +
            '<div style="font-size:13.5px;font-weight:800;color:#0F172A;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">' + safeName + '</div>' +
            '<div style="font-size:11px;color:#64748B;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">' + (it.sub || '') + '</div>' +
          '</div>' +
          '<div style="text-align:right;flex-shrink:0;">' +
            '<div style="font-size:11.5px;font-weight:800;color:#0284C7;margin-bottom:3px;">' + (it.dist || '') + '</div>' +
            '<button class="mappls-go-btn" style="padding:5px 11px;font-size:11px;" onclick="pickNearby(' + it.lat + ',' + it.lon + ',\'' + safeName + '\')">Route</button>' +
          '</div>' +
        '</div>';
      }).join('');
      document.getElementById('nearbySheet').style.display = 'flex';
    };

    function closeNearbySheet() {
      document.getElementById('nearbySheet').style.display = 'none';
    }

    function pickNearby(lat, lon, name) {
      closeNearbySheet();
      document.getElementById('quickDestBox').value = name;
      AndroidBridge.routeToPin(lat, lon, name);
    }

    function selectSkin(idx) {
      curSkinIdx = idx;
      document.querySelectorAll('#skinGrid .skin-btn').forEach(function(b, i) { b.classList.toggle('active', i === idx); });
      AndroidBridge.saveSettings(curSpeedLimit, curNightMode, curClock24h, curSkinIdx);
    }

    function setClockFormat(is24h) {
      curClock24h = is24h;
      document.getElementById('btn12h').classList.toggle('active', !is24h);
      document.getElementById('btn24h').classList.toggle('active', is24h);
      updateMapClock();
      AndroidBridge.saveSettings(curSpeedLimit, curNightMode, curClock24h, curSkinIdx);
    }

    function setSpeedLimit(lim) {
      curSpeedLimit = lim;
      document.getElementById('curLimitLbl').innerText = lim + ' km/h';
      AndroidBridge.saveSettings(curSpeedLimit, curNightMode, curClock24h, curSkinIdx);
    }

    function setThemeMode(mode) {
      curNightMode = mode;
      const names = ['Auto', 'Day', 'Night'];
      document.getElementById('curThemeLbl').innerText = names[mode];
      AndroidBridge.saveSettings(curSpeedLimit, curNightMode, curClock24h, curSkinIdx);
    }

    function applyServiceDetails() {
      const cInt = parseInt(document.getElementById('inChainInt').value) || 500;
      const cDone = parseFloat(document.getElementById('inChainDone').value) || 0;
      const oInt = parseInt(document.getElementById('inOilInt').value) || 3000;
      const oDone = parseFloat(document.getElementById('inOilDone').value) || 0;
      const fInt = parseInt(document.getElementById('inFilterInt').value) || 6000;
      const fDone = parseFloat(document.getElementById('inFilterDone').value) || 0;
      AndroidBridge.saveServiceDetails(cInt, cDone, oInt, oDone, fInt, fDone);
      alert('Service intervals synced to your Round HUD!');
    }

    function setHomeLocation() {
      try {
        const pin = JSON.parse(AndroidBridge.getSelectedPin() || '{}');
        if (pin && pin.lat && pin.lon && (pin.lat !== 0 || pin.lon !== 0)) {
          const lbl = pin.label || 'Home Pin';
          AndroidBridge.savePlace('Home', pin.lat, pin.lon, lbl);
          alert('Home saved to selected pin: ' + lbl);
          return;
        }
      } catch (e) {}
      AndroidBridge.savePlace('Home', currentLat, currentLon, 'Current GPS Home');
      alert('Home saved to current GPS location.');
    }

    function goHomeLocation() {
      const saved = JSON.parse(AndroidBridge.getSavedPlaces() || '{}');
      if (saved['Home']) {
        const p = saved['Home'];
        AndroidBridge.routeToPin(p.lat, p.lon, 'Home: ' + p.label);
      } else {
        setHomeLocation();
      }
    }

    function renderRideHistory() {
      const arr = JSON.parse(AndroidBridge.getRideHistory() || '[]');
      const box = document.getElementById('rideHistoryList');
      if (arr.length === 0) {
        box.innerHTML = '<div style="color:#94A3B8; font-size:12px;">No recorded rides yet. Complete a ride to save GPX.</div>';
        return;
      }
      box.innerHTML = arr.map(function(r) {
        return '<div class="ride-card"><div><b>' + r.title + '</b><div style="font-size:11px;color:#94A3B8;">' + r.date + ' • ' + r.km + ' km • ' + r.mins + ' min</div></div><button class="gpx-btn" onclick="AndroidBridge.exportGpx(' + r.id + ')">GPX</button></div>';
      }).join('');
    }

    function toggleFromToCard(show) {
      document.getElementById('quickSearchPill').style.display = show ? 'none' : 'flex';
      document.getElementById('fromToCard').style.display = show ? 'flex' : 'none';
      document.getElementById('sugBox').style.display = 'none';
    }

    function clearSearchInput() {
      document.getElementById('quickDestBox').value = '';
      document.getElementById('clearSearchBtn').style.display = 'none';
      document.getElementById('sugBox').style.display = 'none';
    }

    let searchTimer = null;
    function onTypeSearch(q) {
      document.getElementById('clearSearchBtn').style.display = (q && q.length > 0) ? 'block' : 'none';
      clearTimeout(searchTimer);
      const box = document.getElementById('sugBox');
      if (!q || q.trim().length < 2) { box.style.display = 'none'; return; }
      searchTimer = setTimeout(function() {
        try {
          const raw = AndroidBridge.searchPlaces(q);
          const list = JSON.parse(raw || '[]');
          if (!list || list.length === 0) { box.style.display = 'none'; return; }
          box.innerHTML = list.map(function(item) {
            const safeName = (item.name || 'Location').replace(/'/g, '');
            return '<div class="sug-item"><div style="flex:1;" onclick="selectSuggestion(' + item.lat + ',' + item.lon + ',\'' + safeName + '\')"><b>📍 ' + safeName + '</b><div class="sug-sub">' + (item.sub || '') + '</div></div><button class="sug-stop-btn" onclick="addStopSuggestion(' + item.lat + ',' + item.lon + ',\'' + safeName + '\')">+ Stop</button></div>';
          }).join('');
          box.style.display = 'flex';
        } catch (e) {}
      }, 240);
    }

    function selectSuggestion(lat, lon, name) {
      document.getElementById('sugBox').style.display = 'none';
      document.getElementById('quickDestBox').value = name;
      AndroidBridge.routeToPin(lat, lon, name);
    }

    function addStopSuggestion(lat, lon, name) {
      document.getElementById('sugBox').style.display = 'none';
      AndroidBridge.addStop(lat, lon, name);
    }

    function startQuickSearch() {
      document.getElementById('sugBox').style.display = 'none';
      const q = document.getElementById('quickDestBox').value;
      if (q) AndroidBridge.planRoute('My Location', q);
    }

    function startFromTo() {
      document.getElementById('sugBox').style.display = 'none';
      const f = document.getElementById('fromBox').value;
      const t = document.getElementById('toBox').value;
      if (t) AndroidBridge.planRoute(f, t);
    }

    function openStepsDrawer() { document.getElementById('stepsDrawer').style.display = 'flex'; }
    function closeStepsDrawer() { document.getElementById('stepsDrawer').style.display = 'none'; }

    window.updateTelemetry = function(d) {
      if (d.lat && d.lon) {
        currentLat = d.lat;
        currentLon = d.lon;
      }
      document.getElementById('mapSpd').innerText = d.speed;
      document.getElementById('statBigSpd').innerText = d.speed;
      document.getElementById('statTripKm').innerText = d.tripKm + ' km';
      document.getElementById('statMoveTime').innerText = d.moveTime;
      document.getElementById('statMaxSpd').innerText = d.maxSpeed + ' km/h';
      document.getElementById('statAvgSpd').innerText = d.avgSpeed + ' km/h';
      document.getElementById('statAlt').innerText = d.alt + ' m';
      document.getElementById('statGpsAcc').innerText = d.acc > 0 ? d.acc + ' m' : 'Searching';
      document.getElementById('savedBleInfo').innerText = d.savedAddr ? ('Saved HUD: ' + d.savedAddr + ' (Auto-Connect ON)') : 'Saved HUD: None';

      if (d.weather) curWeatherStr = d.weather;
      curClock24h = Boolean(d.clock24h);
      document.getElementById('btn12h').classList.toggle('active', !curClock24h);
      document.getElementById('btn24h').classList.toggle('active', curClock24h);

      if (typeof d.skinIdx === 'number') {
        curSkinIdx = d.skinIdx;
        document.querySelectorAll('#skinGrid .skin-btn').forEach(function(b, i) { b.classList.toggle('active', i === curSkinIdx); });
      }

      if (!srvLoadedOnce && d.cInt) {
        srvLoadedOnce = true;
        document.getElementById('inChainInt').value = d.cInt;
        document.getElementById('inChainDone').value = d.cDone;
        document.getElementById('inOilInt').value = d.oInt;
        document.getElementById('inOilDone').value = d.oDone;
        document.getElementById('inFilterInt').value = d.fInt;
        document.getElementById('inFilterDone').value = d.fDone;
      }

      document.getElementById('speedCircle').classList.toggle('overspeed', d.speed > d.speedLimit);
      document.getElementById('hudBleText').innerText = d.ble + ' • Weather: ' + (d.weather || '--');
      document.getElementById('hudMediaText').innerText = d.media ? ('Playing: ' + d.media) : 'Media: None';
      document.getElementById('hudLastJson').innerText = 'Last Packet: ' + d.lastJson;

      if (d.bleDevices) {
        try {
          const devs = JSON.parse(d.bleDevices);
          devs.sort(function(a, b) { return (b.isMotoNav ? 1 : 0) - (a.isMotoNav ? 1 : 0) || (b.rssi - a.rssi); });
          const box = document.getElementById('bleDeviceList');
          if (devs.length === 0) {
            box.innerHTML = '<div style="font-size:11px; color:#94A3B8;">' + (d.savedAddr ? ('Auto-reconnecting to ' + d.savedAddr + '...') : 'No devices found yet. Ensure BT is ON on ESP32 and tap Scan.') + '</div>';
          } else {
            box.innerHTML = devs.map(function(dev) {
              const isConn = (d.connectedAddr === dev.address);
              const isSaved = (d.savedAddr && d.savedAddr.toLowerCase() === dev.address.toLowerCase());
              const badge = dev.isMotoNav ? '🏍️ ' : '📶 ';
              const btnHtml = isConn
                ? '<button class="btn-exit-nav" style="padding:6px 10px;font-size:11px;" onclick="AndroidBridge.disconnectBleDevice()">Disconnect</button>'
                : '<button class="btn-start-nav" style="padding:6px 12px;font-size:11px;margin:0;" onclick="AndroidBridge.connectBleDevice(\'' + dev.address + '\')">Connect</button>';
              return '<div style="background:#0F172A;border:1px solid ' + (dev.isMotoNav ? '#38BDF8' : '#334155') + ';border-radius:12px;padding:9px 11px;display:flex;justify-content:space-between;align-items:center;">' +
                '<div><div style="font-size:13px;font-weight:800;color:#FFF;">' + badge + dev.name + (isSaved ? ' ★' : '') + '</div>' +
                '<div style="font-size:10px;color:#94A3B8;">' + dev.address + ' • Signal ' + dev.rssi + ' dBm</div></div>' + btnHtml + '</div>';
            }).join('');
          }
        } catch (e) {}
      }

      const wps = JSON.parse(d.waypoints || '[]');
      document.getElementById('skipWpBtn').style.display = wps.length > 1 ? 'block' : 'none';

      if (d.active) {
        document.getElementById('idleSearchWrap').style.display = 'none';
        document.getElementById('activeTurnBanner').style.display = 'flex';
        document.getElementById('previewNavBtns').style.display = 'none';
        document.getElementById('activeNavBtns').style.display = 'flex';

        const parts = (d.turn || '200 m • Route').split('•');
        document.getElementById('bannerDist').innerText = (parts[0] || '').trim();
        document.getElementById('bannerRoad').innerText = (parts[1] || d.routeTitle || 'Navigating').trim();
        document.getElementById('bottomEtaMain').innerText = d.eta || d.navStatus;
        document.getElementById('bottomEtaSub').innerText = (d.routeTitle || 'Active Route') + ' • ESP32: ' + d.ble;
      } else if (d.preview) {
        document.getElementById('idleSearchWrap').style.display = 'flex';
        document.getElementById('activeTurnBanner').style.display = 'none';
        document.getElementById('previewNavBtns').style.display = 'flex';
        document.getElementById('activeNavBtns').style.display = 'none';

        document.getElementById('bottomEtaMain').innerText = d.eta || 'Route Preview';
        document.getElementById('bottomEtaSub').innerText = d.routeTitle || 'Tap Start to begin';
      } else {
        document.getElementById('idleSearchWrap').style.display = 'flex';
        document.getElementById('activeTurnBanner').style.display = 'none';
        document.getElementById('previewNavBtns').style.display = 'none';
        document.getElementById('activeNavBtns').style.display = 'none';

        document.getElementById('bottomEtaMain').innerText = d.navStatus;
        document.getElementById('bottomEtaSub').innerText = d.hasGps ? ('GPS Lock (' + d.acc + 'm) • ESP32: ' + d.ble) : ('Waiting for GPS • ESP32: ' + d.ble);
      }

      if (d.steps && d.steps !== lastStepsStr) {
        lastStepsStr = d.steps;
        try {
          const arr = JSON.parse(d.steps);
          const list = document.getElementById('stepsList');
          if (arr.length > 0) {
            list.innerHTML = arr.map(function(s) {
              return '<div class="step-item"><span><b>' + s.dir + '</b> • ' + s.road + '</span><span style="color:#0284C7;font-weight:800;">' + s.dist + '</span></div>';
            }).join('');
          }
        } catch (e) {}
      }
    };
  </script>
</body>
</html>
""".trimIndent()
}