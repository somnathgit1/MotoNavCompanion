package com.motonav.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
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
            return MotoNavBridgeService.instance?.searchSuggestionsNative(query) ?: "[]"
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
            ContextCompat.startForegroundService(this@MainActivity, Intent(this@MainActivity, MotoNavBridgeService::class.java))
            MotoNavBridgeService.instance?.findNearestPetrolPump(autoStart = false)
        }

        @JavascriptInterface
        fun findAtm() {
            ContextCompat.startForegroundService(this@MainActivity, Intent(this@MainActivity, MotoNavBridgeService::class.java))
            MotoNavBridgeService.instance?.findNearestAtm(autoStart = false)
        }

        @JavascriptInterface
        fun startNav() {
            MotoNavBridgeService.instance?.startActiveNavigation()
        }

        @JavascriptInterface
        fun stopNav() {
            MotoNavBridgeService.instance?.stopBuiltInNavigation(true)
        }

        @JavascriptInterface
        fun toggleVoice(): Boolean {
            MotoNavBridgeService.voiceEnabled = !MotoNavBridgeService.voiceEnabled
            return MotoNavBridgeService.voiceEnabled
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

        val root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#0B0E14")) }
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.userAgentString = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    pageLoaded = true
                }
            }
            addJavascriptInterface(MotoBridgeJS(), "AndroidBridge")
        }

        root.addView(webView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        setContentView(root)

        webView.loadDataWithBaseURL("https://localhost/", buildCockpitHtml(), "text/html", "UTF-8", null)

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
                        put("batt", MotoNavBridgeService.phoneBatteryPct)
                        put("speed", MotoNavBridgeService.liveSpeedKmh)
                        put("speedLimit", MotoNavBridgeService.speedLimitKmh)
                        put("night", MotoNavBridgeService.instance?.isNightActive() ?: true)
                        put("nightMode", MotoNavBridgeService.nightModeOverride)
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
                        put("poly", MotoNavBridgeService.activeRoutePolylineJson)
                        put("steps", MotoNavBridgeService.stepsListJson)
                        put("waypoints", MotoNavBridgeService.waypointsListJson)
                    }
                    val jsCall = "window.updateTelemetry(" + payload.toString() + ");"
                    webView.evaluateJavascript(jsCall, null)
                }
                handler.postDelayed(this, 900L)
            }
        })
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

    private fun buildCockpitHtml(): String = """
<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
  <link href="https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.css" rel="stylesheet" />
  <style>
    * { box-sizing: border-box; margin: 0; padding: 0; font-family: 'Roboto', system-ui, -apple-system, sans-serif; -webkit-tap-highlight-color: transparent; }
    body, html { width: 100%; height: 100%; overflow: hidden; background: #161B24; color: #fff; }

    .tab-page { position: absolute; top: 0; left: 0; right: 0; bottom: 58px; display: none; overflow-y: auto; }
    .tab-page.active { display: block; }
    #pageMap { overflow: hidden; }
    #map { position: absolute; inset: 0; width: 100%; height: 100%; z-index: 1; background: #1E2633; }
    .maplibregl-ctrl-attrib, .maplibregl-ctrl-logo { display: none !important; }

    .gmap-search-wrap {
      position: absolute; top: 12px; left: 12px; right: 12px; z-index: 12;
      display: flex; flex-direction: column; gap: 6px;
    }
    .gmap-pill {
      background: #202124; border: 1px solid #3C4043; border-radius: 28px;
      padding: 6px 12px; display: flex; align-items: center; gap: 8px;
      box-shadow: 0 4px 16px rgba(0,0,0,0.55);
    }
    .gmap-pill input {
      flex: 1; background: transparent; border: none; outline: none;
      color: #E8EAED; font-size: 14px; padding: 6px 2px;
    }
    .gmap-go-btn {
      background: #4285F4; color: #FFF; border: none; border-radius: 20px;
      padding: 8px 14px; font-size: 12px; font-weight: 800;
    }
    .gmap-directions-toggle {
      background: #303134; color: #8AB4F8; border: none; border-radius: 50%;
      width: 32px; height: 32px; font-size: 15px; font-weight: 900;
    }

    .quick-chips-row { display: flex; gap: 6px; overflow-x: auto; padding-bottom: 2px; }
    .quick-chips-row::-webkit-scrollbar { display: none; }
    .q-chip {
      background: #202124; border: 1px solid #3C4043; color: #E8EAED;
      border-radius: 99px; padding: 6px 11px; font-size: 11px; font-weight: 800;
      white-space: nowrap; box-shadow: 0 2px 8px rgba(0,0,0,0.45);
    }
    .q-chip.active { background: #1A3A5A; border-color: #38BDF8; color: #38BDF8; }
    .q-chip.pin-home { background: #123524; border-color: #34A853; color: #81C995; }
    .q-chip.sos { background: #4A1515; border-color: #EA4335; color: #F28B82; }

    .from-to-card {
      display: none; flex-direction: column; gap: 7px;
      background: #202124; border: 1px solid #3C4043; border-radius: 20px;
      padding: 12px; box-shadow: 0 8px 24px rgba(0,0,0,0.65);
    }
    .ft-row { display: flex; align-items: center; gap: 8px; }
    .ft-dot-a { width: 10px; height: 10px; border-radius: 50%; border: 2.5px solid #8AB4F8; }
    .ft-dot-b { width: 10px; height: 10px; border-radius: 50%; background: #EA4335; }
    .from-to-card input {
      flex: 1; background: #303134; border: 1px solid #4A4D51; border-radius: 10px;
      color: #FFF; font-size: 13px; padding: 8px 10px; outline: none;
    }

    .suggestions-box {
      display: none; flex-direction: column; background: #202124;
      border: 1px solid #3C4043; border-radius: 16px; overflow: hidden;
      box-shadow: 0 8px 24px rgba(0,0,0,0.75);
    }
    .sug-item {
      padding: 10px 14px; border-bottom: 1px solid #303134; font-size: 13px; color: #E8EAED;
      display: flex; justify-content: space-between; align-items: center;
    }
    .sug-sub { font-size: 11px; color: #9AA0A6; margin-top: 2px; }
    .sug-stop-btn {
      background: #303134; color: #81C995; border: 1px solid #81C995; border-radius: 8px;
      padding: 4px 8px; font-size: 10px; font-weight: 800;
    }

    .gmap-nav-banner {
      display: none; position: absolute; top: 12px; left: 12px; right: 12px; z-index: 15;
      background: #0F9D58; border-radius: 18px; padding: 12px 15px;
      box-shadow: 0 8px 24px rgba(0,0,0,0.65); align-items: center; gap: 12px;
    }
    .nav-turn-icon { width: 38px; height: 38px; flex-shrink: 0; }
    .nav-turn-icon svg { width: 38px; height: 38px; fill: #FFFFFF; }
    .nav-turn-info { flex: 1; overflow: hidden; }
    .nav-turn-dist { font-size: 22px; font-weight: 900; color: #FFFFFF; line-height: 1.05; }
    .nav-turn-road { font-size: 14px; font-weight: 700; color: #E8F5E9; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; margin-top: 2px; }
    .btn-skip-wp {
      background: rgba(0,0,0,0.28); color: #FFF; border: 1px solid rgba(255,255,255,0.4);
      border-radius: 12px; padding: 6px 10px; font-size: 11px; font-weight: 800;
    }

    .gmap-fabs {
      position: absolute; right: 12px; top: 145px; z-index: 11;
      display: flex; flex-direction: column; gap: 9px;
    }
    .gmap-fab {
      width: 44px; height: 44px; border-radius: 50%;
      background: #202124; border: 1px solid #3C4043; color: #E8EAED;
      font-size: 17px; display: flex; align-items: center; justify-content: center;
      box-shadow: 0 4px 14px rgba(0,0,0,0.55);
    }
    .gmap-fab.active { color: #8AB4F8; border-color: #8AB4F8; }

    .map-clock-card {
      position: absolute; left: 14px; bottom: 152px; z-index: 11;
      background: rgba(18, 22, 30, 0.88);
      backdrop-filter: blur(8px);
      border: 1.5px solid rgba(0, 229, 255, 0.45);
      border-radius: 16px;
      padding: 7px 12px;
      box-shadow: 0 6px 18px rgba(0,0,0,0.65);
      pointer-events: none;
    }
    .mc-time {
      font-size: 19px; font-weight: 900; color: #FFFFFF; line-height: 1;
      font-variant-numeric: tabular-nums; letter-spacing: -0.5px;
    }
    .mc-time span { color: #00E5FF; }
    .mc-date {
      font-size: 9.5px; font-weight: 800; color: #8AB4F8;
      letter-spacing: 0.5px; margin-top: 3px; text-transform: uppercase;
    }

    .gmap-speed-circle {
      position: absolute; left: 14px; bottom: 84px; z-index: 11;
      width: 58px; height: 58px; border-radius: 50%;
      background: #202124; border: 3.5px solid #E8EAED;
      display: flex; flex-direction: column; align-items: center; justify-content: center;
      box-shadow: 0 4px 14px rgba(0,0,0,0.65);
    }
    .gmap-speed-circle.overspeed { border-color: #EA4335; background: #4A1515; }
    .spd-num { font-size: 19px; font-weight: 900; color: #FFF; line-height: 1; }
    .spd-lbl { font-size: 9px; font-weight: 700; color: #9AA0A6; }

    .gmap-bottom-card {
      position: absolute; bottom: 10px; left: 12px; right: 12px; z-index: 12;
      background: #202124; border: 1px solid #3C4043; border-radius: 20px;
      padding: 12px 14px; display: flex; align-items: center; justify-content: space-between;
      box-shadow: 0 -4px 20px rgba(0,0,0,0.65);
    }
    .eta-main { font-size: 18px; font-weight: 900; color: #81C995; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .eta-sub { font-size: 11px; color: #9AA0A6; font-weight: 600; margin-top: 1px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .btn-start-nav {
      background: #0F9D58; color: #FFF; border: none; border-radius: 99px;
      padding: 10px 16px; font-size: 13px; font-weight: 900; margin-right: 6px;
    }
    .btn-exit-nav {
      background: #EA4335; color: #FFF; border: none; border-radius: 99px;
      padding: 10px 14px; font-size: 13px; font-weight: 900;
    }
    .btn-steps-nav {
      background: #303134; color: #8AB4F8; border: none; border-radius: 99px;
      padding: 10px 12px; font-size: 12px; font-weight: 800; margin-right: 6px;
    }

    .steps-drawer {
      position: absolute; inset: 12px; z-index: 25; background: #202124;
      border: 1px solid #3C4043; border-radius: 20px; padding: 16px;
      display: none; flex-direction: column;
    }
    .steps-header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; }
    .steps-list { flex: 1; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; }
    .step-item { background: #303134; padding: 11px 12px; border-radius: 12px; display: flex; justify-content: space-between; font-size: 13px; }

    .pad-page { padding: 16px; background: #11141A; }
    .page-title { font-size: 20px; font-weight: 900; color: #8AB4F8; margin-bottom: 12px; }
    .hero-speed {
      background: #202124; border: 1px solid #3C4043; border-radius: 20px;
      padding: 16px; text-align: center; margin-bottom: 12px;
    }
    .hero-num { font-size: 52px; font-weight: 900; color: #81C995; line-height: 1; }
    .hero-lbl { font-size: 11px; font-weight: 800; color: #9AA0A6; margin-top: 4px; }
    .stats-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-bottom: 14px; }
    .stat-card { background: #202124; border: 1px solid #3C4043; border-radius: 14px; padding: 12px; }
    .sc-val { font-size: 18px; font-weight: 900; color: #FFFFFF; }
    .sc-lbl { font-size: 10px; color: #9AA0A6; font-weight: 700; margin-top: 2px; }

    .ride-card {
      background: #202124; border: 1px solid #3C4043; border-radius: 14px; padding: 12px;
      margin-bottom: 8px; display: flex; justify-content: space-between; align-items: center;
    }
    .gpx-btn {
      background: #303134; color: #8AB4F8; border: 1px solid #8AB4F8; border-radius: 8px;
      padding: 6px 10px; font-size: 11px; font-weight: 800;
    }

    .setup-card { background: #202124; border: 1px solid #3C4043; border-radius: 16px; padding: 14px; margin-bottom: 10px; }
    .srv-form-row { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 8px; font-size: 12px; }
    .srv-form-row input {
      width: 74px; background: #303134; border: 1px solid #4A4D51; color: #FFF;
      border-radius: 8px; padding: 6px 8px; font-size: 12px; text-align: right;
    }
    .skin-grid { display: grid; grid-template-columns: 1fr 1fr 1fr; gap: 6px; margin-top: 8px; }
    .skin-btn {
      background: #303134; border: 1.5px solid #4A4D51; color: #E8EAED;
      border-radius: 10px; padding: 8px 4px; font-size: 11px; font-weight: 800; text-align: center;
    }
    .skin-btn.active { border-color: #00E5FF; background: #143246; color: #00E5FF; }

    .full-btn {
      width: 100%; background: #202124; border: 1px solid #3C4043; color: #E8EAED;
      padding: 12px; border-radius: 12px; font-size: 13px; font-weight: 800; margin-bottom: 8px; text-align: left;
    }
    .full-btn.blue { background: #4285F4; border-color: #4285F4; color: #FFF; }
    .json-box { font-family: monospace; font-size: 10px; color: #8AB4F8; background: #11141A; padding: 8px; border-radius: 8px; word-break: break-all; margin-top: 6px; }

    .bottom-nav {
      position: fixed; bottom: 0; left: 0; right: 0; height: 58px; z-index: 30;
      background: #202124; border-top: 1px solid #3C4043; display: flex;
    }
    .nav-item {
      flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center;
      gap: 2px; color: #9AA0A6; font-size: 11px; font-weight: 800; border: none; background: transparent;
    }
    .nav-item.active { color: #8AB4F8; }
    .nav-icon { font-size: 18px; }

    /* 3D DIRECTIONAL NAVIGATION ARROW POINTER */
    .nav-3d-arrow {
      width: 44px; height: 44px;
      display: flex; align-items: center; justify-content: center;
      filter: drop-shadow(0 4px 10px rgba(0, 0, 0, 0.85));
    }
    .nav-3d-arrow svg {
      width: 38px; height: 38px;
      overflow: visible;
    }
  </style>
</head>
<body>

  <!-- TAB 1: 3D MAP + LIVE CLOCK/DATE/WEATHER CARD -->
  <div id="pageMap" class="tab-page active">
    <div id="map"></div>

    <div class="gmap-search-wrap" id="idleSearchWrap">
      <div class="gmap-pill" id="quickSearchPill">
        <span style="font-size:15px;">🔍</span>
        <input id="quickDestBox" type="text" placeholder="Search place or tap map..." oninput="onTypeSearch(this.value)" />
        <button class="gmap-go-btn" onclick="startQuickSearch()">GO</button>
        <button class="gmap-directions-toggle" onclick="toggleFromToCard(true)" title="From and To">↱</button>
      </div>

      <div class="from-to-card" id="fromToCard">
        <div class="ft-row">
          <div class="ft-dot-a"></div>
          <input id="fromBox" type="text" value="My Location" placeholder="Start location" />
          <button class="gmap-directions-toggle" onclick="toggleFromToCard(false)">✕</button>
        </div>
        <div class="ft-row">
          <div class="ft-dot-b"></div>
          <input id="toBox" type="text" placeholder="Destination" oninput="onTypeSearch(this.value)" />
          <button class="gmap-go-btn" onclick="startFromTo()">FIND</button>
        </div>
      </div>

      <div class="quick-chips-row">
        <button class="q-chip" id="homeRouteChip" onclick="goHomeLocation()">🏠 Home</button>
        <button class="q-chip pin-home" onclick="setHomeLocation()">📌 Set Home</button>
        <button class="q-chip" onclick="AndroidBridge.findFuel()">⛽ Fuel</button>
        <button class="q-chip" onclick="AndroidBridge.findAtm()">🏧 ATM</button>
        <button class="q-chip" onclick="AndroidBridge.importGpx()">📂 GPX</button>
        <button class="q-chip sos" onclick="AndroidBridge.shareSosWhatsApp()">🆘 SOS</button>
      </div>

      <div class="suggestions-box" id="sugBox"></div>
    </div>

    <div class="gmap-nav-banner" id="activeTurnBanner">
      <div class="nav-turn-icon" id="bannerArrow">
        <svg viewBox="0 0 24 24"><path d="M12 2L4.5 9.5l1.42 1.42L11 5.84V22h2V5.84l5.08 5.08 1.42-1.42z"/></svg>
      </div>
      <div class="nav-turn-info" onclick="openStepsDrawer()">
        <div class="nav-turn-dist" id="bannerDist">200 m</div>
        <div class="nav-turn-road" id="bannerRoad">Following Route</div>
      </div>
      <button class="btn-skip-wp" id="skipWpBtn" style="display:none;" onclick="AndroidBridge.skipStop()">Skip Stop</button>
    </div>

    <div class="gmap-fabs">
      <button class="gmap-fab" onclick="cycleMapStyle()" title="Map Layers">🗺️</button>
      <button class="gmap-fab active" id="tiltBtn" onclick="toggle3DTilt()" title="3D Tilt">🧭</button>
      <button class="gmap-fab active" id="followBtn" onclick="recenterCamera()" title="Re-center">🎯</button>
      <button class="gmap-fab active" id="voiceBtn" onclick="toggleVoice()" title="Voice">🔊</button>
    </div>

    <div class="map-clock-card">
      <div class="mc-time" id="mapClockTime">--<span>:</span>--</div>
      <div class="mc-date" id="mapClockDate">TUE 01 DEC • 28°C</div>
    </div>

    <div class="gmap-speed-circle" id="speedCircle">
      <div class="spd-num" id="mapSpd">0</div>
      <div class="spd-lbl">km/h</div>
    </div>

    <div class="gmap-bottom-card">
      <div style="flex:1; overflow:hidden; padding-right:8px;">
        <div class="eta-main" id="bottomEtaMain">Ready to Ride</div>
        <div class="eta-sub" id="bottomEtaSub">Tap map or search destination</div>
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

    <div class="steps-drawer" id="stepsDrawer">
      <div class="steps-header">
        <h3 style="color:#8AB4F8;">Turn-by-Turn Steps</h3>
        <button class="btn-exit-nav" onclick="closeStepsDrawer()">Close</button>
      </div>
      <div class="steps-list" id="stepsList">
        <div style="color:#9AA0A6; font-size:13px;">Start navigation to see steps.</div>
      </div>
    </div>
  </div>

  <!-- TAB 2: RIDE STATISTICS + GPX HISTORY -->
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
    <button class="full-btn" onclick="AndroidBridge.resetTrip()" style="text-align:center; color:#F28B82;">Reset Live Odometer</button>

    <div class="page-title" style="margin-top:14px; font-size:16px;">Completed Rides (GPX Export)</div>
    <div id="rideHistoryList"><div style="color:#9AA0A6; font-size:12px;">Completed rides appear here automatically.</div></div>
  </div>

  <!-- TAB 3: BLUETOOTH DEVICE SCANNER, ROUND HUD SKINS & SERVICE SETUP -->
  <div id="pageHud" class="tab-page pad-page">
    <div class="page-title">ESP32 Round HUD & Pairing</div>

    <div class="setup-card">
      <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:8px;">
        <div>
          <div style="font-size:13px; font-weight:900; color:#E8EAED;">Bluetooth Auto-Connect HUD</div>
          <div style="font-size:11px; color:#81C995;" id="hudBleText">Tap Scan to find ESP32</div>
        </div>
        <button class="gmap-go-btn" onclick="AndroidBridge.scanBleDevices()">🔍 Scan</button>
      </div>
      <div style="font-size:11px; color:#8AB4F8; margin-bottom:6px;" id="savedBleInfo">Saved HUD: None</div>
      <div id="bleDeviceList" style="display:flex; flex-direction:column; gap:6px; margin-top:6px;">
        <div style="font-size:11px; color:#9AA0A6;">Pair once and MotoNav will auto-connect to your saved ESP32.</div>
      </div>
      <button class="full-btn" style="margin-top:8px; margin-bottom:0; padding:8px 10px; font-size:11px; text-align:center; color:#F28B82;" onclick="AndroidBridge.forgetSavedBle()">Forget Saved Bluetooth Device</button>
      <div style="font-size:11px; color:#FFD600; margin-top:8px;" id="hudMediaText">Media: None</div>
      <div class="json-box" id="hudLastJson">Last Packet: None</div>
    </div>

    <div class="setup-card">
      <div style="font-size:13px; font-weight:800; color:#E8EAED;">Round HUD Cluster Skin</div>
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
      <div style="font-size:13px; font-weight:800; color:#E8EAED; margin-bottom:8px;">Clock Format, Speed Alert & Theme</div>
      <div style="display:flex; gap:6px; margin-bottom:8px;">
        <button class="q-chip active" id="btn12h" onclick="setClockFormat(false)">12-Hr AM/PM</button>
        <button class="q-chip" id="btn24h" onclick="setClockFormat(true)">24-Hr</button>
      </div>
      <div style="display:flex; gap:6px; margin-bottom:8px;">
        <button class="q-chip" onclick="setSpeedLimit(60)">Limit 60</button>
        <button class="q-chip" onclick="setSpeedLimit(80)">Limit 80</button>
        <button class="q-chip" onclick="setSpeedLimit(100)">Limit 100</button>
        <span style="font-size:12px; color:#8AB4F8; align-self:center; margin-left:4px;" id="curLimitLbl">80 km/h</span>
      </div>
      <div style="display:flex; gap:6px;">
        <button class="q-chip" onclick="setThemeMode(0)">Auto Sunset</button>
        <button class="q-chip" onclick="setThemeMode(1)">Day</button>
        <button class="q-chip" onclick="setThemeMode(2)">Night</button>
        <span style="font-size:12px; color:#81C995; align-self:center; margin-left:4px;" id="curThemeLbl">Auto</span>
      </div>
    </div>

    <div class="setup-card">
      <div style="font-size:13px; font-weight:800; color:#E8EAED; margin-bottom:8px;">Bike Service Intervals & Done (km)</div>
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
      <span class="nav-icon">🗺️</span><span>Explore / Nav</span>
    </button>
    <button class="nav-item" id="navStats" onclick="switchTab('pageStats', 'navStats')">
      <span class="nav-icon">📊</span><span>Trips & GPX</span>
    </button>
    <button class="nav-item" id="navHud" onclick="switchTab('pageHud', 'navHud')">
      <span class="nav-icon">🏍️</span><span>Round HUD</span>
    </button>
  </div>

  <script src="https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.js"></script>
  <script>
    const OLA_MAPS_API_KEY = "PASTE_YOUR_OLA_MAPS_API_KEY_HERE";
    const hasOlaMapsKey = OLA_MAPS_API_KEY && !OLA_MAPS_API_KEY.startsWith("PASTE_");

    let curSpeedLimit = 80, curNightMode = 0, curClock24h = false, curSkinIdx = 0, lastNightState = null;
    let curWeatherStr = '--°C', srvLoadedOnce = false;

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
      document.getElementById('mapClockTime').innerHTML = hhStr + '<span>:</span>' + mmStr + '<small style="font-size:11px;color:#00E5FF;">' + ampm + '</small>';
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
      if (pageId === 'pageMap' && typeof map !== 'undefined') setTimeout(function() { map.resize(); }, 100);
      if (pageId === 'pageStats') renderRideHistory();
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
      alert('Home saved to current GPS location (' + currentLat.toFixed(4) + ', ' + currentLon.toFixed(4) + ').');
    }

    function goHomeLocation() {
      const saved = JSON.parse(AndroidBridge.getSavedPlaces() || '{}');
      if (saved['Home']) {
        const p = saved['Home'];
        setDestPin(p.lat, p.lon);
        AndroidBridge.routeToPin(p.lat, p.lon, 'Home: ' + p.label);
      } else {
        setHomeLocation();
      }
    }

    function renderRideHistory() {
      const arr = JSON.parse(AndroidBridge.getRideHistory() || '[]');
      const box = document.getElementById('rideHistoryList');
      if (arr.length === 0) {
        box.innerHTML = '<div style="color:#9AA0A6; font-size:12px;">No recorded rides yet. Complete a ride to save GPX.</div>';
        return;
      }
      box.innerHTML = arr.map(function(r) {
        return '<div class="ride-card"><div><b>' + r.title + '</b><div style="font-size:11px;color:#9AA0A6;">' + r.date + ' • ' + r.km + ' km • ' + r.mins + ' min</div></div><button class="gpx-btn" onclick="AndroidBridge.exportGpx(' + r.id + ')">GPX</button></div>';
      }).join('');
    }

    const mapStyles = hasOlaMapsKey ? [
      'https://api.olamaps.io/tiles/vector/v1/styles/default-light-standard/style.json',
      'https://api.olamaps.io/tiles/vector/v1/styles/default-dark-standard/style.json',
      'https://api.olamaps.io/tiles/vector/v1/styles/default-dark-standard-satellite/style.json'
    ] : [
      {
        version: 8,
        sources: { base: { type: 'raster', tiles: ['https://tile.openstreetmap.org/{z}/{x}/{y}.png'], tileSize: 256 } },
        layers: [{ id: 'base', type: 'raster', source: 'base' }]
      },
      {
        version: 8,
        sources: { base: { type: 'raster', tiles: ['https://a.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}.png'], tileSize: 256 } },
        layers: [{ id: 'base', type: 'raster', source: 'base' }]
      },
      {
        version: 8,
        sources: { base: { type: 'raster', tiles: ['https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}'], tileSize: 256 } },
        layers: [{ id: 'base', type: 'raster', source: 'base' }]
      }
    ];

    let styleIdx = 0, autoFollow = true, is3DTilt = true, lastPolyStr = "", lastStepsStr = "", initialCentered = false;
    let currentLat = 22.5726, currentLon = 88.3639, currentBearing = 0, cachedRouteGeoJson = null, wasNavActive = false;

    const map = new maplibregl.Map({
      container: 'map',
      style: mapStyles[0],
      center: [88.3639, 22.5726],
      zoom: 16.5,
      pitch: 62,
      bearing: 0,
      transformRequest: function(url, resourceType) {
        if (hasOlaMapsKey && url && url.indexOf('api.olamaps.io') !== -1) {
          const sep = url.indexOf('?') !== -1 ? '&' : '?';
          return {
            url: url + sep + 'api_key=' + encodeURIComponent(OLA_MAPS_API_KEY),
            headers: { 'X-Request-Id': 'motonav-' + Date.now() }
          };
        }
        return { url: url };
      }
    });

    function ensureRouteLayers() {
      if (!map.isStyleLoaded()) return false;
      if (!map.getSource('routeSrc')) {
        map.addSource('routeSrc', {
          type: 'geojson',
          data: cachedRouteGeoJson || { type: 'Feature', geometry: { type: 'LineString', coordinates: [] } }
        });
      }
      if (!map.getLayer('routeCasing')) {
        map.addLayer({
          id: 'routeCasing',
          type: 'line',
          source: 'routeSrc',
          layout: { 'line-join': 'round', 'line-cap': 'round' },
          paint: { 'line-color': '#0D3B82', 'line-width': 15 }
        });
      }
      if (!map.getLayer('routeCore')) {
        map.addLayer({
          id: 'routeCore',
          type: 'line',
          source: 'routeSrc',
          layout: { 'line-join': 'round', 'line-cap': 'round' },
          paint: { 'line-color': '#4285F4', 'line-width': 9 }
        });
      }
      return true;
    }

    map.on('load', ensureRouteLayers);
    map.on('style.load', ensureRouteLayers);

    // 3D Navigation Arrow Marker (not a round dot)
    const arrowEl = document.createElement('div');
    arrowEl.className = 'nav-3d-arrow';
    arrowEl.innerHTML =
      '<svg viewBox="0 0 36 36">' +
        '<polygon points="18,3 31,31 18,24 5,31" fill="#1A73E8" stroke="#FFFFFF" stroke-width="2.2" stroke-linejoin="round"/>' +
        '<polygon points="18,6 27,27 18,22" fill="#669DF6" opacity="0.85"/>' +
      '</svg>';
    const riderMarker = new maplibregl.Marker({ element: arrowEl, rotationAlignment: 'map', pitchAlignment: 'map' })
      .setLngLat([88.3639, 22.5726])
      .addTo(map);

    let startMarker = null, destMarker = null;

    function setDestPin(lat, lon) {
      if (destMarker) destMarker.remove();
      destMarker = new maplibregl.Marker({ color: '#EA4335' }).setLngLat([lon, lat]).addTo(map);
    }

    function setStartPin(lat, lon) {
      if (startMarker) startMarker.remove();
      startMarker = new maplibregl.Marker({ color: '#0F9D58' }).setLngLat([lon, lat]).addTo(map);
    }

    map.on('dragstart', function() {
      autoFollow = false;
      document.getElementById('followBtn').classList.remove('active');
    });

    map.on('click', function(e) {
      document.getElementById('sugBox').style.display = 'none';
      setDestPin(e.lngLat.lat, e.lngLat.lng);
      document.getElementById('quickDestBox').value = e.lngLat.lat.toFixed(4) + ', ' + e.lngLat.lng.toFixed(4);
      AndroidBridge.routeToPin(e.lngLat.lat, e.lngLat.lng, 'Dropped Pin');
    });

    document.getElementById('quickDestBox').addEventListener('keydown', function(e) {
      if (e.key === 'Enter') startQuickSearch();
    });
    document.getElementById('toBox').addEventListener('keydown', function(e) {
      if (e.key === 'Enter') startFromTo();
    });

    function toggleFromToCard(show) {
      document.getElementById('quickSearchPill').style.display = show ? 'none' : 'flex';
      document.getElementById('fromToCard').style.display = show ? 'flex' : 'none';
      document.getElementById('sugBox').style.display = 'none';
    }

    let searchTimer = null;
    function onTypeSearch(q) {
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
            return '<div class="sug-item"><div style="flex:1;" onclick="selectSuggestion(' + item.lat + ',' + item.lon + ',\'' + safeName + '\')"><b>' + safeName + '</b><div class="sug-sub">' + (item.sub || '') + '</div></div><button class="sug-stop-btn" onclick="addStopSuggestion(' + item.lat + ',' + item.lon + ',\'' + safeName + '\')">+ Stop</button></div>';
          }).join('');
          box.style.display = 'flex';
        } catch (e) {}
      }, 280);
    }

    function selectSuggestion(lat, lon, name) {
      document.getElementById('sugBox').style.display = 'none';
      document.getElementById('quickDestBox').value = name;
      setDestPin(lat, lon);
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

    function cycleMapStyle() {
      styleIdx = (styleIdx + 1) % mapStyles.length;
      map.setStyle(mapStyles[styleIdx]);
    }

    function toggle3DTilt() {
      is3DTilt = !is3DTilt;
      document.getElementById('tiltBtn').classList.toggle('active', is3DTilt);
      map.easeTo({ pitch: is3DTilt ? 62 : 0, bearing: is3DTilt ? currentBearing : 0, duration: 400 });
    }

    function recenterCamera() {
      autoFollow = true;
      document.getElementById('followBtn').classList.add('active');
      map.easeTo({
        center: [currentLon, currentLat],
        zoom: 17.2,
        pitch: is3DTilt ? 62 : 0,
        bearing: is3DTilt ? currentBearing : 0,
        duration: 500
      });
    }

    function toggleVoice() {
      const on = AndroidBridge.toggleVoice();
      const btn = document.getElementById('voiceBtn');
      btn.innerText = on ? '🔊' : '🔇';
      btn.classList.toggle('active', on);
    }

    function openStepsDrawer() { document.getElementById('stepsDrawer').style.display = 'flex'; }
    function closeStepsDrawer() { document.getElementById('stepsDrawer').style.display = 'none'; }

    window.updateTelemetry = function(d) {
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

      const spdCircle = document.getElementById('speedCircle');
      spdCircle.classList.toggle('overspeed', d.speed > d.speedLimit);

      document.getElementById('hudBleText').innerText = d.ble + ' • Weather: ' + (d.weather || '--');
      document.getElementById('hudMediaText').innerText = d.media ? ('Playing: ' + d.media) : 'Media: None';
      document.getElementById('hudLastJson').innerText = 'Last Packet: ' + d.lastJson;

      if (d.bleDevices) {
        try {
          const devs = JSON.parse(d.bleDevices);
          devs.sort(function(a, b) { return (b.isMotoNav ? 1 : 0) - (a.isMotoNav ? 1 : 0) || (b.rssi - a.rssi); });
          const box = document.getElementById('bleDeviceList');
          if (devs.length === 0) {
            box.innerHTML = '<div style="font-size:11px; color:#9AA0A6;">' + (d.savedAddr ? ('Auto-reconnecting to ' + d.savedAddr + '...') : 'No devices found yet. Ensure BT is ON on ESP32 and tap Scan.') + '</div>';
          } else {
            box.innerHTML = devs.map(function(dev) {
              const isConn = (d.connectedAddr === dev.address);
              const isSaved = (d.savedAddr && d.savedAddr.toLowerCase() === dev.address.toLowerCase());
              const badge = dev.isMotoNav ? '🏍️ ' : '📶 ';
              const btnHtml = isConn
                ? '<button class="btn-exit-nav" style="padding:6px 10px;font-size:11px;" onclick="AndroidBridge.disconnectBleDevice()">Disconnect</button>'
                : '<button class="btn-start-nav" style="padding:6px 12px;font-size:11px;margin:0;" onclick="AndroidBridge.connectBleDevice(\'' + dev.address + '\')">Connect</button>';
              return '<div style="background:#303134;border:1px solid ' + (dev.isMotoNav ? '#00E5FF' : '#4A4D51') + ';border-radius:12px;padding:9px 11px;display:flex;justify-content:space-between;align-items:center;">' +
                '<div><div style="font-size:13px;font-weight:800;color:#FFF;">' + badge + dev.name + (isSaved ? ' ★' : '') + '</div>' +
                '<div style="font-size:10px;color:#9AA0A6;">' + dev.address + ' • Signal ' + dev.rssi + ' dBm</div></div>' + btnHtml + '</div>';
            }).join('');
          }
        } catch (e) {}
      }

      if (lastNightState !== d.night && styleIdx !== 2) {
        lastNightState = d.night;
        styleIdx = d.night ? 1 : 0;
        map.setStyle(mapStyles[styleIdx]);
      }

      const wps = JSON.parse(d.waypoints || '[]');
      document.getElementById('skipWpBtn').style.display = wps.length > 1 ? 'block' : 'none';

      if (d.active && !wasNavActive) {
        recenterCamera();
      }
      wasNavActive = Boolean(d.active);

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
        if (startMarker) { startMarker.remove(); startMarker = null; }
        if (destMarker) { destMarker.remove(); destMarker = null; }
      }

      if (d.lat && d.lon) {
        currentLat = d.lat;
        currentLon = d.lon;
        currentBearing = d.bearing || 0;
        riderMarker.setLngLat([currentLon, currentLat]);
        riderMarker.setRotation(currentBearing);

        if (!initialCentered && d.hasGps) {
          initialCentered = true;
          map.jumpTo({ center: [currentLon, currentLat], zoom: 16.5, pitch: is3DTilt ? 62 : 0 });
        } else if (autoFollow) {
          map.easeTo({
            center: [currentLon, currentLat],
            zoom: d.active ? 17.2 : 16.5,
            bearing: is3DTilt ? currentBearing : 0,
            pitch: is3DTilt ? 62 : 0,
            duration: 850
          });
        }
      }

      if (d.poly && d.poly !== lastPolyStr) {
        try {
          const latLonPts = JSON.parse(d.poly);
          if (latLonPts.length > 1) {
            const lngLatCoords = latLonPts.map(function(p) { return [p[1], p[0]]; });
            cachedRouteGeoJson = {
              type: 'Feature',
              geometry: { type: 'LineString', coordinates: lngLatCoords }
            };
            if (ensureRouteLayers()) {
              map.getSource('routeSrc').setData(cachedRouteGeoJson);
              lastPolyStr = d.poly;

              const firstPt = lngLatCoords[0];
              const lastPt = lngLatCoords[lngLatCoords.length - 1];
              setStartPin(firstPt[1], firstPt[0]);
              setDestPin(lastPt[1], lastPt[0]);

              autoFollow = false;
              document.getElementById('followBtn').classList.remove('active');
              const bounds = new maplibregl.LngLatBounds(firstPt, firstPt);
              lngLatCoords.forEach(function(c) { bounds.extend(c); });
              map.fitBounds(bounds, { padding: { top: 130, bottom: 130, left: 45, right: 45 }, pitch: 35, duration: 900 });
            }
          } else if (latLonPts.length === 0 && map.getSource('routeSrc')) {
            lastPolyStr = d.poly;
            cachedRouteGeoJson = { type: 'Feature', geometry: { type: 'LineString', coordinates: [] } };
            map.getSource('routeSrc').setData(cachedRouteGeoJson);
          }
        } catch (e) {}
      }

      if (d.steps && d.steps !== lastStepsStr) {
        lastStepsStr = d.steps;
        try {
          const arr = JSON.parse(d.steps);
          const list = document.getElementById('stepsList');
          if (arr.length > 0) {
            list.innerHTML = arr.map(function(s) {
              return '<div class="step-item"><span><b>' + s.dir + '</b> • ' + s.road + '</span><span style="color:#8AB4F8;font-weight:800;">' + s.dist + '</span></div>';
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