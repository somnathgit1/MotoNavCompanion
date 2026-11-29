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
        fun searchDestination(query: String) {
            if (query.isNotBlank()) {
                startService(Intent(this@MainActivity, MotoNavBridgeService::class.java))
                MotoNavBridgeService.instance?.startBuiltInNavigation(query.trim())
            }
        }

        @JavascriptInterface
        fun routeToPin(lat: Double, lon: Double) {
            startService(Intent(this@MainActivity, MotoNavBridgeService::class.java))
            MotoNavBridgeService.instance?.routeToCoordinates(lat, lon, "Dropped Pin")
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
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#0B0E14")) }
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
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

        webView.loadDataWithBaseURL("https://motonav.local/", buildCockpitHtml(), "text/html", "UTF-8", null)

        requestAllPermissions()
        startService(Intent(this, MotoNavBridgeService::class.java))
        handleIncomingShareIntent(intent)

        handler.post(object : Runnable {
            override fun run() {
                if (pageLoaded) {
                    val tripKm = String.format(Locale.US, "%.2f", MotoNavBridgeService.tripDistanceMeters / 1000.0)
                    val payload = JSONObject().apply {
                        put("ble", MotoNavBridgeService.statusText)
                        put("navStatus", MotoNavBridgeService.navStatusText)
                        put("active", MotoNavBridgeService.isRouteActive)
                        put("turn", MotoNavBridgeService.nextTurnBanner)
                        put("eta", MotoNavBridgeService.etaSummary)
                        put("lat", MotoNavBridgeService.liveLat)
                        put("lon", MotoNavBridgeService.liveLon)
                        put("bearing", MotoNavBridgeService.liveBearing)
                        put("speed", MotoNavBridgeService.liveSpeedKmh)
                        put("maxSpeed", MotoNavBridgeService.maxSpeedKmh)
                        put("tripKm", tripKm)
                        put("voice", MotoNavBridgeService.voiceEnabled)
                        put("poly", MotoNavBridgeService.activeRoutePolylineJson)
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
                MotoNavBridgeService.instance?.startBuiltInNavigation(cleanQuery)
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
    #map { position: absolute; inset: 0; width: 100%; height: 100%; z-index: 1; }
    .leaflet-control-attribution, .leaflet-control-zoom { display: none !important; }

    .top-bar { position: absolute; top: 14px; left: 12px; right: 12px; z-index: 10; display: flex; flex-direction: column; gap: 8px; }
    .search-box {
      display: flex; align-items: center; gap: 8px;
      background: rgba(18, 22, 30, 0.94); border: 1px solid #2D3545;
      border-radius: 16px; padding: 6px 10px; box-shadow: 0 8px 24px rgba(0,0,0,0.6);
    }
    .search-box input {
      flex: 1; background: transparent; border: none; outline: none;
      color: #FFF; font-size: 15px; padding: 6px 4px;
    }
    .btn-go {
      background: #0F9D58; color: #FFF; border: none; border-radius: 12px;
      padding: 8px 14px; font-weight: 800; font-size: 13px;
    }
    .turn-banner {
      display: none; align-items: center; justify-content: space-between;
      background: #004D40; color: #FFF; border-radius: 16px; padding: 12px 16px;
      box-shadow: 0 8px 20px rgba(0,0,0,0.6); border: 1px solid rgba(255,255,255,0.15);
    }
    .turn-title { font-size: 16px; font-weight: 900; }
    .turn-sub { font-size: 12px; color: #A7FFEB; margin-top: 2px; }
    .btn-stop { background: #EA4335; border: none; color: #FFF; font-weight: 800; padding: 8px 12px; border-radius: 10px; font-size: 12px; }

    .fab-col { position: absolute; right: 12px; top: 135px; z-index: 10; display: flex; flex-direction: column; gap: 10px; }
    .fab {
      width: 46px; height: 46px; border-radius: 50%;
      background: rgba(20, 25, 34, 0.92); border: 1px solid #30394A;
      color: #FFF; font-size: 18px; display: flex; align-items: center; justify-content: center;
      box-shadow: 0 4px 14px rgba(0,0,0,0.5);
    }
    .fab.active { border-color: #38BDF8; color: #38BDF8; }

    .bottom-sheet {
      position: absolute; bottom: 0; left: 0; right: 0; z-index: 10;
      background: rgba(15, 19, 26, 0.96); border-top: 1px solid #262E3D;
      border-radius: 22px 22px 0 0; padding: 14px 16px 18px 16px;
      box-shadow: 0 -8px 30px rgba(0,0,0,0.75);
    }
    .telemetry-grid { display: grid; grid-template-columns: repeat(4, 1fr); gap: 8px; margin-bottom: 12px; }
    .stat-box { background: #171D27; border: 1px solid #252E3D; border-radius: 12px; padding: 8px 6px; text-align: center; }
    .stat-val { font-size: 16px; font-weight: 900; color: #FFD600; }
    .stat-lbl { font-size: 10px; font-weight: 700; color: #8B949E; margin-top: 2px; }

    .status-strip { display: flex; justify-content: space-between; align-items: center; font-size: 12px; color: #94A3B8; margin-bottom: 10px; }
    .ble-badge { color: #00E676; font-weight: 800; }

    .action-row { display: flex; gap: 8px; overflow-x: auto; }
    .chip {
      flex: 1; background: #1E2532; border: 1px solid #313C4E; color: #E2E8F0;
      border-radius: 10px; padding: 9px 8px; font-size: 11px; font-weight: 700; white-space: nowrap;
    }

    .rider-dot {
      width: 22px; height: 22px; border-radius: 50%;
      background: #1E88E5; border: 3px solid #FFF;
      box-shadow: 0 0 14px rgba(30, 136, 229, 0.9);
    }
  </style>
</head>
<body>
  <div id="map"></div>

  <div class="top-bar">
    <div class="search-box">
      <input id="destBox" type="text" placeholder="Where to? (or tap map to drop pin)" />
      <button class="btn-go" onclick="startSearch()">GO</button>
    </div>
    <div class="turn-banner" id="turnBanner">
      <div>
        <div class="turn-title" id="turnTitle">200 m • Turn</div>
        <div class="turn-sub" id="turnSub">Calculating ETA...</div>
      </div>
      <button class="btn-stop" onclick="AndroidBridge.stopNav()">END</button>
    </div>
  </div>

  <div class="fab-col">
    <button class="fab" id="layerBtn" onclick="cycleLayer()" title="Switch Map Style">🛰️</button>
    <button class="fab active" id="followBtn" onclick="toggleFollow()" title="Re-center GPS">🎯</button>
    <button class="fab active" id="voiceBtn" onclick="toggleVoice()" title="Voice Guidance">🔊</button>
  </div>

  <div class="bottom-sheet">
    <div class="status-strip">
      <span class="ble-badge" id="bleStatus">BLE: Scanning...</span>
      <span id="navStatus">Tap map to route</span>
    </div>
    <div class="telemetry-grid">
      <div class="stat-box"><div class="stat-val" id="spdVal">0</div><div class="stat-lbl">KM/H</div></div>
      <div class="stat-box"><div class="stat-val" id="tripVal">0.00</div><div class="stat-lbl">TRIP KM</div></div>
      <div class="stat-box"><div class="stat-val" id="maxVal">0</div><div class="stat-lbl">MAX SPD</div></div>
      <div class="stat-box"><div class="stat-val" id="etaVal">--</div><div class="stat-lbl">ETA</div></div>
    </div>
    <div class="action-row">
      <button class="chip" onclick="AndroidBridge.grantPermissions()">Permissions</button>
      <button class="chip" onclick="AndroidBridge.openNotificationAccess()">Notif Access</button>
      <button class="chip" onclick="AndroidBridge.reconnectBle()">Pair ESP32</button>
      <button class="chip" onclick="AndroidBridge.testCall()">Test Call</button>
      <button class="chip" onclick="AndroidBridge.resetTrip()">Reset Trip</button>
    </div>
  </div>

  <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
  <script>
    const layers = [
      L.tileLayer('https://{s}.basemaps.cartocdn.com/rastertiles/voyager/{z}/{x}/{y}{r}.png', { maxZoom: 19 }),
      L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}', { maxZoom: 19 }),
      L.tileLayer('https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png', { maxZoom: 19 })
    ];
    let layerIdx = 0, autoFollow = true, lastPolyStr = "";

    const map = L.map('map', { zoomControl: false, attributionControl: false }).setView([22.5726, 88.3639], 16);
    layers[0].addTo(map);

    const riderIcon = L.divIcon({ className: 'rider-dot', iconSize: [22, 22], iconAnchor: [11, 11] });
    const riderMarker = L.marker([22.5726, 88.3639], { icon: riderIcon }).addTo(map);
    let routeLine = null, destMarker = null;

    map.on('dragstart', () => {
      autoFollow = false;
      document.getElementById('followBtn').classList.remove('active');
    });

    map.on('click', (e) => {
      if (destMarker) map.removeLayer(destMarker);
      destMarker = L.marker([e.latlng.lat, e.latlng.lng]).addTo(map);
      AndroidBridge.routeToPin(e.latlng.lat, e.latlng.lng);
    });

    function startSearch() {
      const q = document.getElementById('destBox').value;
      if (q) AndroidBridge.searchDestination(q);
    }

    function cycleLayer() {
      map.removeLayer(layers[layerIdx]);
      layerIdx = (layerIdx + 1) % layers.length;
      layers[layerIdx].addTo(map);
    }

    function toggleFollow() {
      autoFollow = true;
      document.getElementById('followBtn').classList.add('active');
    }

    function toggleVoice() {
      const enabled = AndroidBridge.toggleVoice();
      const btn = document.getElementById('voiceBtn');
      btn.innerText = enabled ? '🔊' : '🔇';
      btn.classList.toggle('active', enabled);
    }

    window.updateTelemetry = function(d) {
      document.getElementById('bleStatus').innerText = 'ESP32: ' + d.ble;
      document.getElementById('navStatus').innerText = d.navStatus;
      document.getElementById('spdVal').innerText = d.speed;
      document.getElementById('tripVal').innerText = d.tripKm;
      document.getElementById('maxVal').innerText = d.maxSpeed;
      document.getElementById('etaVal').innerText = d.active ? d.eta.split('•')[0] : '--';

      const banner = document.getElementById('turnBanner');
      if (d.active) {
        banner.style.display = 'flex';
        document.getElementById('turnTitle').innerText = d.turn || 'Navigating';
        document.getElementById('turnSub').innerText = d.eta || '';
      } else {
        banner.style.display = 'none';
      }

      if (d.lat && d.lon) {
        riderMarker.setLatLng([d.lat, d.lon]);
        if (autoFollow) map.setView([d.lat, d.lon], map.getZoom());
      }

      if (d.poly && d.poly !== lastPolyStr) {
        lastPolyStr = d.poly;
        if (routeLine) map.removeLayer(routeLine);
        try {
          const pts = JSON.parse(d.poly);
          if (pts.length > 1) {
            routeLine = L.polyline(pts, { color: '#651FFF', weight: 7, opacity: 0.92 }).addTo(map);
            map.fitBounds(routeLine.getBounds(), { padding: [70, 70] });
          }
        } catch (e) {}
      }
    };
  </script>
</body>
</html>
""".trimIndent()
}