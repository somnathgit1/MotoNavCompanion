package com.motonav.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import org.json.JSONObject
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val handler = Handler(Looper.getMainLooper())
    private var pageLoaded = false

    inner class MotoBridgeJS {
        @JavascriptInterface
        fun planRoute(fromText: String, toText: String) {
            startService(Intent(this@MainActivity, MotoNavBridgeService::class.java))
            MotoNavBridgeService.instance?.planFromToRoute(fromText, toText)
        }

        @JavascriptInterface
        fun routeToPin(lat: Double, lon: Double) {
            startService(Intent(this@MainActivity, MotoNavBridgeService::class.java))
            MotoNavBridgeService.instance?.routeToCoordinates(lat, lon, "Pinned Spot")
        }

        @JavascriptInterface
        fun stopNav() {
            MotoNavBridgeService.instance?.stopBuiltInNavigation()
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
        fun grantPermissions() {
            runOnUiThread { requestAllPermissions() }
        }

        @JavascriptInterface
        fun openNotificationAccess() {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        @JavascriptInterface
        fun reconnectBle() {
            startService(Intent(this@MainActivity, MotoNavBridgeService::class.java))
            MotoNavBridgeService.instance?.startBleScan()
        }

        @JavascriptInterface
        fun testCall() {
            MotoNavBridgeService.instance?.sendJson(JSONObject().apply {
                put("type", "call")
                put("ringing", true)
                put("caller", "Rider Friend")
            })
        }

        @JavascriptInterface
        fun testNotif() {
            MotoNavBridgeService.instance?.sendJson(JSONObject().apply {
                put("type", "notification")
                put("app", "WhatsApp")
                put("title", "Riding Group")
                put("text", "Meet at highway dhaba in 10 mins!")
            })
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
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.userAgentString = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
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

        // Passing null baseUrl prevents Referer-header blocks on public map tile servers
        webView.loadDataWithBaseURL(null, buildCockpitHtml(), "text/html", "UTF-8", null)

        requestAllPermissions()
        startService(Intent(this, MotoNavBridgeService::class.java))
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
                        put("lastJson", MotoNavBridgeService.lastSentJson)
                        put("navStatus", MotoNavBridgeService.navStatusText)
                        put("routeTitle", MotoNavBridgeService.routeSummaryTitle)
                        put("active", MotoNavBridgeService.isRouteActive)
                        put("turn", MotoNavBridgeService.nextTurnBanner)
                        put("eta", MotoNavBridgeService.etaSummary)
                        put("lat", MotoNavBridgeService.liveLat)
                        put("lon", MotoNavBridgeService.liveLon)
                        put("hasGps", MotoNavBridgeService.hasRealGps)
                        put("alt", MotoNavBridgeService.liveAltMeters)
                        put("acc", MotoNavBridgeService.liveAccuracyMeters)
                        put("batt", MotoNavBridgeService.phoneBatteryPct)
                        put("speed", MotoNavBridgeService.liveSpeedKmh)
                        put("maxSpeed", MotoNavBridgeService.maxSpeedKmh)
                        put("avgSpeed", avgSpd)
                        put("tripKm", String.format(Locale.US, "%.2f", tripKm))
                        put("moveTime", String.format(Locale.US, "%02d:%02d", mins, secs))
                        put("voice", MotoNavBridgeService.voiceEnabled)
                        put("poly", MotoNavBridgeService.activeRoutePolylineJson)
                        put("steps", MotoNavBridgeService.stepsListJson)
                    }
                    webView.evaluateJavascript("window.updateTelemetry(${payload});", null)
                }
                handler.postDelayed(this, 1000L)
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
            Manifest.permission.ANSWER_PHONE_CALLS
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
  <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css" />
  <style>
    * { box-sizing: border-box; margin: 0; padding: 0; font-family: 'Roboto', system-ui, -apple-system, sans-serif; }
    body, html { width: 100%; height: 100%; overflow: hidden; background: #0B0E14; color: #fff; }

    /* Tab Pages Container (leaves 62px at bottom for Tab Bar) */
    .tab-page { position: absolute; top: 0; left: 0; right: 0; bottom: 62px; display: none; overflow-y: auto; }
    .tab-page.active { display: block; }
    #pageMap { overflow: hidden; }
    #map { position: absolute; inset: 0; width: 100%; height: 100%; z-index: 1; background: #161B22; }
    .leaflet-control-attribution, .leaflet-control-zoom { display: none !important; }

    /* Google Maps Style From -> To Top Card */
    .route-card {
      position: absolute; top: 12px; left: 12px; right: 12px; z-index: 10;
      background: rgba(16, 20, 28, 0.96); border: 1px solid #2A3242;
      border-radius: 18px; padding: 10px 12px; box-shadow: 0 10px 28px rgba(0,0,0,0.65);
    }
    .input-row { display: flex; align-items: center; gap: 8px; }
    .dot-from { width: 10px; height: 10px; border-radius: 50%; background: #38BDF8; flex-shrink: 0; }
    .dot-to   { width: 10px; height: 10px; border-radius: 50%; background: #EA4335; flex-shrink: 0; }
    .route-card input {
      flex: 1; background: #1A202C; border: 1px solid #2D3748; border-radius: 10px;
      color: #FFF; font-size: 13px; padding: 8px 10px; outline: none;
    }
    .divider-row { display: flex; align-items: center; justify-content: space-between; margin: 6px 0; padding-left: 18px; }
    .btn-swap { background: #242C3A; border: none; color: #94A3B8; border-radius: 8px; padding: 3px 10px; font-size: 12px; font-weight: 800; }
    .btn-route {
      background: #0F9D58; color: #FFF; border: none; border-radius: 10px;
      padding: 8px 14px; font-size: 13px; font-weight: 800;
    }

    /* Active Turn Banner */
    .turn-banner {
      display: none; align-items: center; justify-content: space-between;
      margin-top: 8px; background: #004D40; border-radius: 12px; padding: 10px 12px;
    }
    .turn-title { font-size: 15px; font-weight: 900; color: #FFF; }
    .turn-sub { font-size: 11px; color: #A7FFEB; margin-top: 2px; }
    .btn-stop { background: #EA4335; border: none; color: #FFF; font-weight: 800; padding: 7px 11px; border-radius: 9px; font-size: 11px; }

    /* Right Map Floating Buttons */
    .fab-col { position: absolute; right: 12px; top: 158px; z-index: 10; display: flex; flex-direction: column; gap: 9px; }
    .fab {
      width: 44px; height: 44px; border-radius: 50%;
      background: rgba(18, 22, 30, 0.94); border: 1px solid #30394A;
      color: #FFF; font-size: 17px; display: flex; align-items: center; justify-content: center;
      box-shadow: 0 4px 12px rgba(0,0,0,0.5);
    }
    .fab.active { border-color: #38BDF8; color: #38BDF8; }

    /* Bottom Mini HUD Bar on Map */
    .map-bottom-bar {
      position: absolute; bottom: 10px; left: 12px; right: 12px; z-index: 10;
      background: rgba(16, 20, 28, 0.95); border: 1px solid #2A3242;
      border-radius: 16px; padding: 10px 14px; display: flex; align-items: center; justify-content: space-between;
    }
    .live-spd-pill { font-size: 20px; font-weight: 900; color: #FFD600; }
    .live-spd-unit { font-size: 11px; color: #94A3B8; font-weight: 700; }
    .map-status-txt { font-size: 12px; color: #CBD5E1; font-weight: 600; max-width: 170px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }

    /* Steps Modal Drawer */
    .steps-drawer {
      position: absolute; inset: 12px; z-index: 20; background: #111620;
      border: 1px solid #2D3748; border-radius: 18px; padding: 16px;
      display: none; flex-direction: column;
    }
    .steps-header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; }
    .steps-list { flex: 1; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; }
    .step-item { background: #18202C; padding: 10px 12px; border-radius: 10px; display: flex; justify-content: space-between; font-size: 13px; }

    /* TAB 2: RIDE STATISTICS PAGE */
    .pad-page { padding: 18px 16px; }
    .page-title { font-size: 21px; font-weight: 900; color: #FFD600; margin-bottom: 14px; }
    .hero-speed {
      background: radial-gradient(circle at top, #1A2436, #101520);
      border: 2px solid #2B364A; border-radius: 22px; padding: 20px; text-align: center; margin-bottom: 14px;
    }
    .hero-num { font-size: 56px; font-weight: 900; color: #00E676; line-height: 1; }
    .hero-lbl { font-size: 12px; font-weight: 800; color: #94A3B8; letter-spacing: 1px; margin-top: 4px; }
    .stats-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; margin-bottom: 16px; }
    .stat-card { background: #141923; border: 1px solid #252E3E; border-radius: 14px; padding: 14px 12px; }
    .sc-val { font-size: 20px; font-weight: 900; color: #FFFFFF; }
    .sc-lbl { font-size: 11px; color: #8B949E; font-weight: 700; margin-top: 3px; }

    /* TAB 3: HUD & SETUP PAGE */
    .setup-card { background: #141923; border: 1px solid #252E3E; border-radius: 16px; padding: 14px; margin-bottom: 12px; }
    .full-btn {
      width: 100%; background: #1E2634; border: 1px solid #323F54; color: #FFF;
      padding: 13px; border-radius: 12px; font-size: 14px; font-weight: 800; margin-bottom: 10px; text-align: left;
    }
    .full-btn.green { background: #0F9D58; border-color: #0F9D58; }
    .json-box { font-family: monospace; font-size: 11px; color: #38BDF8; background: #0B0E14; padding: 10px; border-radius: 8px; word-break: break-all; margin-top: 8px; }

    /* Bottom Navigation Bar */
    .bottom-nav {
      position: fixed; bottom: 0; left: 0; right: 0; height: 62px; z-index: 30;
      background: #0F131A; border-top: 1px solid #232B3A; display: flex;
    }
    .nav-item {
      flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center;
      gap: 3px; color: #64748B; font-size: 11px; font-weight: 800; border: none; background: transparent;
    }
    .nav-item.active { color: #FFD600; }
    .nav-icon { font-size: 18px; }

    .rider-dot {
      width: 20px; height: 20px; border-radius: 50%;
      background: #1E88E5; border: 3px solid #FFF; box-shadow: 0 0 12px #1E88E5;
    }
  </style>
</head>
<body>

  <!-- TAB 1: GOOGLE MAPS STYLE INTERACTIVE MAP & FROM -> TO -->
  <div id="pageMap" class="tab-page active">
    <div id="map"></div>

    <div class="route-card">
      <div class="input-row">
        <div class="dot-from"></div>
        <input id="fromBox" type="text" value="My Location" placeholder="From (Start location)" />
        <button class="btn-swap" onclick="swapLocations()" title="Swap From & To">⇅</button>
      </div>
      <div class="input-row" style="margin-top:6px;">
        <div class="dot-to"></div>
        <input id="toBox" type="text" placeholder="To (Destination or tap map)" />
        <button class="btn-route" onclick="startFromToRoute()">GO</button>
      </div>

      <div class="turn-banner" id="turnBanner">
        <div onclick="openStepsDrawer()" style="flex:1;">
          <div class="turn-title" id="turnTitle">200 m • Turn</div>
          <div class="turn-sub" id="turnSub">Tap for turn list</div>
        </div>
        <button class="btn-stop" onclick="AndroidBridge.stopNav()">END</button>
      </div>
    </div>

    <div class="fab-col">
      <button class="fab" onclick="cycleLayer()" title="Map Style">🛰️</button>
      <button class="fab active" id="followBtn" onclick="recenterMap()" title="My Location">🎯</button>
      <button class="fab active" id="voiceBtn" onclick="toggleVoice()" title="Voice">🔊</button>
      <button class="fab" onclick="openStepsDrawer()" title="Turn Steps">📋</button>
    </div>

    <div class="map-bottom-bar">
      <div>
        <span class="live-spd-pill" id="mapSpd">0</span> <span class="live-spd-unit">km/h</span>
      </div>
      <div class="map-status-txt" id="mapStatus">Ready • Tap map to route</div>
      <div style="font-size:11px; font-weight:800; color:#00E676;" id="mapBleBadge">BLE</div>
    </div>

    <div class="steps-drawer" id="stepsDrawer">
      <div class="steps-header">
        <h3 style="color:#FFD600;">Turn-by-Turn Directions</h3>
        <button class="btn-stop" onclick="closeStepsDrawer()">CLOSE</button>
      </div>
      <div class="steps-list" id="stepsList">
        <div style="color:#94A3B8; font-size:13px;">Start a route to see step-by-step directions.</div>
      </div>
    </div>
  </div>

  <!-- TAB 2: RIDE STATISTICS & TELEMETRY -->
  <div id="pageStats" class="tab-page pad-page">
    <div class="page-title">Ride Telemetry & Stats</div>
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
      <div class="stat-card"><div class="sc-val" id="statBatt">--%</div><div class="sc-lbl">PHONE BATTERY</div></div>
      <div class="stat-card"><div class="sc-val" id="statCoords">--</div><div class="sc-lbl">COORDINATES</div></div>
    </div>
    <button class="full-btn" onclick="AndroidBridge.resetTrip()" style="text-align:center; color:#FF5252;">Reset Trip Odometer & Max Speed</button>
  </div>

  <!-- TAB 3: ESP32-S HUD BRIDGE & SETTINGS -->
  <div id="pageHud" class="tab-page pad-page">
    <div class="page-title">ESP32-S Round HUD Setup</div>
    <div class="setup-card">
      <div style="font-size:13px; color:#94A3B8;">Bluetooth LE Bridge Status</div>
      <div style="font-size:18px; font-weight:900; color:#00E676; margin-top:4px;" id="hudBleText">Scanning...</div>
      <div class="json-box" id="hudLastJson">Last Packet: None</div>
    </div>

    <button class="full-btn green" onclick="AndroidBridge.reconnectBle()">1. Connect / Reconnect to MotoNav-Bridge</button>
    <button class="full-btn" onclick="AndroidBridge.grantPermissions()">2. Grant GPS, Bluetooth & Call Permissions</button>
    <button class="full-btn" onclick="AndroidBridge.openNotificationAccess()">3. Enable WhatsApp & SMS Notification Access</button>
    <button class="full-btn" onclick="AndroidBridge.testCall()">4. Test Incoming Call Popup (Accept / Decline)</button>
    <button class="full-btn" onclick="AndroidBridge.testNotif()">5. Test WhatsApp Notification Popup</button>
  </div>

  <!-- BOTTOM TAB BAR -->
  <div class="bottom-nav">
    <button class="nav-item active" id="navMap" onclick="switchTab('pageMap', 'navMap')">
      <span class="nav-icon">🗺️</span><span>Map</span>
    </button>
    <button class="nav-item" id="navStats" onclick="switchTab('pageStats', 'navStats')">
      <span class="nav-icon">📊</span><span>Statistics</span>
    </button>
    <button class="nav-item" id="navHud" onclick="switchTab('pageHud', 'navHud')">
      <span class="nav-icon">🏍️</span><span>HUD & Setup</span>
    </button>
  </div>

  <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
  <script>
    function switchTab(pageId, navId) {
      document.querySelectorAll('.tab-page').forEach(p => p.classList.remove('active'));
      document.querySelectorAll('.nav-item').forEach(n => n.classList.remove('active'));
      document.getElementById(pageId).classList.add('active');
      document.getElementById(navId).classList.add('active');
      if (pageId === 'pageMap' && typeof map !== 'undefined') {
        setTimeout(() => map.invalidateSize(), 100);
      }
    }

    // Zero-API-Key Map Tile Layers (Esri Street, Esri Satellite, OSM)
    const layers = [
      L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/{z}/{y}/{x}', { maxZoom: 19 }),
      L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}', { maxZoom: 19 }),
      L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19 })
    ];
    let layerIdx = 0, autoFollow = true, lastPolyStr = "", lastStepsStr = "", initialCentered = false;

    const map = L.map('map', { zoomControl: false, attributionControl: false }).setView([22.5726, 88.3639], 15);
    layers[0].addTo(map);

    const riderIcon = L.divIcon({ className: 'rider-dot', iconSize: [20, 20], iconAnchor: [10, 10] });
    const riderMarker = L.marker([22.5726, 88.3639], { icon: riderIcon }).addTo(map);
    let routeLine = null, destMarker = null;

    map.on('dragstart', () => {
      autoFollow = false;
      document.getElementById('followBtn').classList.remove('active');
    });

    map.on('click', (e) => {
      if (destMarker) map.removeLayer(destMarker);
      destMarker = L.marker([e.latlng.lat, e.latlng.lng]).addTo(map);
      document.getElementById('toBox').value = e.latlng.lat.toFixed(4) + ', ' + e.latlng.lng.toFixed(4);
      AndroidBridge.routeToPin(e.latlng.lat, e.latlng.lng);
    });

    function swapLocations() {
      const f = document.getElementById('fromBox');
      const t = document.getElementById('toBox');
      const tmp = f.value;
      f.value = t.value;
      t.value = tmp;
    }

    function startFromToRoute() {
      const fromVal = document.getElementById('fromBox').value;
      const toVal = document.getElementById('toBox').value;
      if (toVal) AndroidBridge.planRoute(fromVal, toVal);
    }

    function cycleLayer() {
      map.removeLayer(layers[layerIdx]);
      layerIdx = (layerIdx + 1) % layers.length;
      layers[layerIdx].addTo(map);
    }

    function recenterMap() {
      autoFollow = true;
      document.getElementById('followBtn').classList.add('active');
      map.setView(riderMarker.getLatLng(), 16);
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
      document.getElementById('mapStatus').innerText = d.navStatus;
      document.getElementById('mapBleBadge').innerText = d.ble;

      document.getElementById('statBigSpd').innerText = d.speed;
      document.getElementById('statTripKm').innerText = d.tripKm + ' km';
      document.getElementById('statMoveTime').innerText = d.moveTime;
      document.getElementById('statMaxSpd').innerText = d.maxSpeed + ' km/h';
      document.getElementById('statAvgSpd').innerText = d.avgSpeed + ' km/h';
      document.getElementById('statAlt').innerText = d.alt + ' m';
      document.getElementById('statGpsAcc').innerText = d.acc > 0 ? d.acc + ' m' : 'Searching';
      document.getElementById('statBatt').innerText = d.batt >= 0 ? d.batt + '%' : '--%';
      document.getElementById('statCoords').innerText = d.hasGps ? (d.lat.toFixed(3) + ',' + d.lon.toFixed(3)) : 'Waiting';

      document.getElementById('hudBleText').innerText = d.ble;
      document.getElementById('hudLastJson').innerText = 'Last Packet: ' + d.lastJson;

      const banner = document.getElementById('turnBanner');
      if (d.active) {
        banner.style.display = 'flex';
        document.getElementById('turnTitle').innerText = d.turn || 'Navigating';
        document.getElementById('turnSub').innerText = (d.routeTitle ? d.routeTitle + ' • ' : '') + d.eta;
      } else {
        banner.style.display = 'none';
      }

      if (d.lat && d.lon) {
        riderMarker.setLatLng([d.lat, d.lon]);
        if (!initialCentered && d.hasGps) {
          initialCentered = true;
          map.setView([d.lat, d.lon], 16);
        } else if (autoFollow) {
          map.setView([d.lat, d.lon], map.getZoom());
        }
      }

      if (d.poly && d.poly !== lastPolyStr) {
        lastPolyStr = d.poly;
        if (routeLine) map.removeLayer(routeLine);
        try {
          const pts = JSON.parse(d.poly);
          if (pts.length > 1) {
            routeLine = L.polyline(pts, { color: '#651FFF', weight: 7, opacity: 0.94 }).addTo(map);
            map.fitBounds(routeLine.getBounds(), { padding: [110, 70] });
          }
        } catch (e) {}
      }

      if (d.steps && d.steps !== lastStepsStr) {
        lastStepsStr = d.steps;
        try {
          const arr = JSON.parse(d.steps);
          const list = document.getElementById('stepsList');
          if (arr.length > 0) {
            list.innerHTML = arr.map(function(s) { return '<div class="step-item"><span><b>' + s.dir + '</b> • ' + s.road + '</span><span style="color:#FFD600;font-weight:800;">' + s.dist + '</span></div>'; }).join('');
          }
        } catch (e) {}
      }
    };
  </script>
</body>
</html>
""".trimIndent()
}