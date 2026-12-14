package app.mapero.wifi;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;
import android.view.GestureDetector;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.lifecycle.Observer;

import com.google.android.material.button.MaterialButton;
import app.mapero.wifi.data.AppDatabase;
import app.mapero.wifi.data.WifiApSummary;
import app.mapero.wifi.data.WifiMeasurement;
import app.mapero.wifi.data.SignalAggregator;
import app.mapero.wifi.export.Exporter;
import app.mapero.wifi.overlays.PulseOverlay;
import app.mapero.wifi.overlays.WifiInfoWindow;
import app.mapero.wifi.scan.LocationHelper;
import app.mapero.wifi.scan.WifiScanner;
import app.mapero.wifi.scan.WifiScannerHolder;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.osmdroid.config.Configuration;
import org.osmdroid.events.MapListener;
import org.osmdroid.events.ScrollEvent;
import org.osmdroid.events.ZoomEvent;
import org.osmdroid.util.GeoPoint;
import org.osmdroid.views.MapView;
import org.osmdroid.views.overlay.Marker;
import org.osmdroid.views.overlay.Polygon;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends AppCompatActivity implements WifiScanner.Listener {

    private static final String TAG = "MainActivity";
    private static final int REQ_PERMISSIONS = 100;
    private static final int REQ_POST_NOTIFICATIONS = 101;
    private static final String EXTRA_SERVER_URL = "server_url";
    private static final String EXTRA_SERVER_USER = "server_user";
    private static final String EXTRA_SERVER_PASS = "server_pass";
    private static final String EXTRA_AUTO_CONNECT = "auto_connect";
    private static final String EXTRA_STREAMING = "streaming";

    private MapView mapView;
    private TextView statusText;
    private MaterialButton scanButton;
    private MaterialButton followButton;
    private MaterialButton streamButton;
    private MaterialButton centerButton;

    private AppDatabase database;
    private WifiScanner scanner;
    private LocationHelper follower;
    private boolean scanning = false;
    private boolean followMode = false;
    private boolean initialCentered = false;

    private final java.util.Map<String, Marker> markerByBssid = new java.util.HashMap<>();
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private Calibration calibration;
    private java.util.List<WifiMeasurement> lastData;
    private java.util.List<WifiApSummary> lastSummaries;
    private Uploader syncUploader;

    private final List<Polygon> territoryPolygons = new ArrayList<>();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private static final double TERRITORY_RADIUS_M = 75.0;

    // Filtros de red: tipo (0 todas, 1 abiertas, 2 protegidas), banda (0,1,2), señal mínima dBm
    private int filterType = 0;
    private int filterBand = 0;
    private int filterMinSignal = -200;
    private final java.util.Set<String> hiddenNetworkNames = new java.util.HashSet<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Configuración OSMDroid
        Configuration.getInstance().setUserAgentValue(getPackageName());
        Configuration.getInstance().load(
                getApplicationContext(),
                PreferenceManager.getDefaultSharedPreferences(getApplicationContext()));

        setContentView(R.layout.activity_main);

        mapView = findViewById(R.id.map);
        statusText = findViewById(R.id.statusText);
        scanButton = findViewById(R.id.scanButton);
        followButton = findViewById(R.id.followButton);
        streamButton = findViewById(R.id.streamButton);
        centerButton = findViewById(R.id.centerButton);

        mapView.setMultiTouchControls(true);
        mapView.setUseDataConnection(true);
        mapView.getController().setZoom(19.0);

        // Filtra los marcadores visibles según el nivel de zoom.
        mapView.setMapListener(new MapListener() {
            @Override
            public boolean onScroll(ScrollEvent event) {
                return false;
            }

            @Override
            public boolean onZoom(ZoomEvent event) {
                applyZoomFilter();
                return false;
            }
        });
        // Centra en Buenos Aires por defecto (se ajusta con el GPS)
        mapView.getController().setCenter(new GeoPoint(-34.6118, -58.4173));

        database = AppDatabase.getInstance(this);
        calibration = Calibration.load(this);
        scanner = WifiScannerHolder.get(this);
        follower = new LocationHelper(this);
        syncUploader = new Uploader(this);

        scanButton.setOnClickListener(v -> {
            if (scanning) {
                stopScanning();
            } else {
                startScanningIfPermitted();
            }
        });

        setupFollowUi();
        updateFollowButton();
        updateStreamButton();

        uiHandler.post(territoryLoop);
        applyServerConfig();
        applyDevIntentConfig(getIntent());

        // Observa las mediciones, las agrega por trilateración y pinta los puntos
        Observer<List<WifiMeasurement>> observer = data -> {
            lastData = data;
            refreshMap();
        };
        database.wifiDao().observeAll().observe(this, observer);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyDevIntentConfig(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        mapView.onResume();
        if (hasNeededPermissions()) {
            follower.start(null); // re-registra sin pisar el callback de centrado
        }
        // Sincroniza el estado del botón con el servicio en primer plano.
        scanning = scanner.isRunning();
        scanButton.setText(scanning ? R.string.stop : R.string.start);
        scanner.addListener(this);

        // Si hay sesión y streaming activo, sube automáticamente lo pendiente.
        ServerConfig sc = ServerConfig.load(this);
        if (sc.streaming && sc.hasToken()) {
            syncUploader.syncAll();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        mapView.onPause();
        follower.stop();
        scanner.removeListener(this);
    }

    private void startScanningIfPermitted() {
        if (!hasNeededPermissions()) {
            requestNeededPermissions();
            return;
        }
        startScanning();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSIONS) {
            if (hasNeededPermissions()) {
                startScanning();
            } else {
                Toast.makeText(this, "Necesitamos los permisos para poder mapear", Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == REQ_POST_NOTIFICATIONS) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                // Permiso concedido, iniciar escaneo
                startScanning();
            } else {
                Toast.makeText(this, "Necesitamos permiso para mostrar la notificación del mapeo",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    private boolean hasNeededPermissions() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.NEARBY_WIFI_DEVICES)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
            if (Build.VERSION.SDK_INT >= 33
                    && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    private void requestNeededPermissions() {
        List<String> perms = new ArrayList<>();
        perms.add(Manifest.permission.ACCESS_FINE_LOCATION);
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES);
            perms.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        ActivityCompat.requestPermissions(
                this, perms.toArray(new String[0]), REQ_PERMISSIONS);
    }

    private void startScanning() {
        // Android 13+ requiere permiso POST_NOTIFICATIONS para mostrar la notificación del servicio
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIFICATIONS);
                return; // Esperar callback en onRequestPermissionsResult
            }
        }
        scanning = true;
        scanButton.setText(R.string.stop);
        statusText.setText(R.string.stopped);
        Intent svc = new Intent(this, ScanService.class);
        svc.setAction(ScanService.ACTION_START);
        ContextCompat.startForegroundService(this, svc);
    }

    private void stopScanning() {
        scanning = false;
        scanButton.setText(R.string.start);
        statusText.setText(R.string.stopped);
        Intent svc = new Intent(this, ScanService.class);
        svc.setAction(ScanService.ACTION_STOP);
        startService(svc);
    }

    // ---- Seguimiento de posición GPS ----

    private void setupFollowUi() {
        centerButton.setOnClickListener(v -> {
            android.location.Location loc = follower.getLastLocation();
            if (loc != null) {
                mapView.getController().animateTo(
                        new GeoPoint(loc.getLatitude(), loc.getLongitude()));
            } else {
                Toast.makeText(this, "Todavía sin posición GPS", Toast.LENGTH_SHORT).show();
            }
        });

        streamButton.setOnClickListener(v -> {
            ServerConfig config = ServerConfig.load(this);
            boolean turningOn = !config.streaming;
            if (turningOn && !config.hasToken()) {
                // Sin sesión no se puede subir: pedir login directamente.
                Toast.makeText(this, "Primero conectate al servidor", Toast.LENGTH_SHORT).show();
                showServerDialog();
                return;
            }
            config.streaming = turningOn;
            config.save(this);
            updateStreamButton();
            if (config.streaming) {
                syncUploader.syncAll(); // sube lo recolectado con streaming apagado
            }
        });

        followButton.setOnClickListener(v -> {
            followMode = !followMode;
            updateFollowButton();
        });

        // Cuando el usuario desliza el mapa, deja de seguir automáticamente.
        GestureDetector dragDetector = new GestureDetector(this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onScroll(MotionEvent e1, MotionEvent e2,
                                            float dX, float dY) {
                        if (followMode) {
                            followMode = false;
                            updateFollowButton();
                        }
                        return false;
                    }

                    @Override
                    public boolean onFling(MotionEvent e1, MotionEvent e2,
                                           float vX, float vY) {
                        if (followMode) {
                            followMode = false;
                            updateFollowButton();
                        }
                        return false;
                    }
                });

        mapView.setOnTouchListener((v, event) -> dragDetector.onTouchEvent(event));

        follower.start(location ->
                runOnUiThread(() -> {
                    if (!initialCentered) {
                        // Primera posición: centra el mapa y recién ahí activa el seguimiento.
                        mapView.getController().setCenter(new GeoPoint(
                                location.getLatitude(), location.getLongitude()));
                        initialCentered = true;
                        followMode = true;
                        updateFollowButton();
                    } else if (followMode) {
                        mapView.getController().animateTo(new GeoPoint(
                                location.getLatitude(), location.getLongitude()));
                    }
                }));
    }

    private void updateFollowButton() {
        followButton.setText(followMode ? R.string.follow_on : R.string.follow_off);
    }

    private void updateStreamButton() {
        boolean streaming = ServerConfig.load(this).streaming;
        streamButton.setText(streaming ? R.string.stream_on : R.string.stream_off);
        int tint = ContextCompat.getColor(this,
                streaming ? R.color.stream_on : R.color.stream_off);
        streamButton.setBackgroundTintList(
                android.content.res.ColorStateList.valueOf(tint));

        // Círculo verde junto al título "Mapero" cuando el streaming está activo.
        if (getSupportActionBar() != null) {
            getSupportActionBar().setLogo(streaming
                    ? ContextCompat.getDrawable(this, R.drawable.dot_green)
                    : null);
        }
    }

    private void applyDevIntentConfig(Intent intent) {
        if (intent == null) return;
        Bundle extras = intent.getExtras();
        if (extras == null) return;

        String url = trimToEmpty(extras.getString(EXTRA_SERVER_URL));
        String user = trimToEmpty(extras.getString(EXTRA_SERVER_USER));
        String pass = trimToEmpty(extras.getString(EXTRA_SERVER_PASS));
        boolean hasStreaming = extras.containsKey(EXTRA_STREAMING);
        boolean autoConnect = extras.getBoolean(EXTRA_AUTO_CONNECT, false);

        if (url.isEmpty() && user.isEmpty() && pass.isEmpty() && !hasStreaming && !autoConnect) {
            return;
        }

        ServerConfig config = ServerConfig.load(this);
        if (!url.isEmpty()) config.serverUrl = url;
        if (!user.isEmpty()) config.username = user;
        if (!pass.isEmpty()) config.password = pass;
        if (hasStreaming) config.streaming = extras.getBoolean(EXTRA_STREAMING, config.streaming);
        config.save(this);
        updateStreamButton();

        if (autoConnect) {
            if (config.serverUrl == null || config.serverUrl.trim().isEmpty()
                    || config.username == null || config.username.trim().isEmpty()
                    || config.password == null || config.password.isEmpty()) {
                Toast.makeText(this,
                        "Faltan datos para conectar al servidor", Toast.LENGTH_LONG).show();
                return;
            }
            connect(config.serverUrl.trim(), config.username.trim(), config.password);
        }
    }

    private String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    // ---- Configuración remota (desde el panel admin) ----

    private void applyServerConfig() {
        ioExecutor.execute(() -> {
            try {
                ServerConfig sc = ServerConfig.load(this);
                if (sc.serverUrl == null || sc.serverUrl.isEmpty()) return;
                URL url = new URL(sc.serverUrl + "/api/config");
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(5000);
                try {
                    if (conn.getResponseCode() != 200) return;
                    JSONObject cfg = new JSONObject(readAll(conn.getInputStream()));

                    long interval = cfg.optLong("scanIntervalMs", 0);
                    if (interval > 0) scanner.setScanIntervalBase(interval);

                    JSONObject cal = cfg.optJSONObject("calibration");
                    if (cal != null) {
                        calibration.txPower = cal.optDouble("txPower", calibration.txPower);
                        calibration.pathLossN = cal.optDouble("pathLossN", calibration.pathLossN);
                        calibration.save(this);
                        runOnUiThread(this::refreshMap);
                    }
                } finally {
                    conn.disconnect();
                }
            } catch (Exception e) {
                android.util.Log.w("ConfigRemota", "error: " + e.getMessage());
            }
        });
    }

    // ---- Territorios (juego de conquista) ----

    private final Runnable territoryLoop = new Runnable() {
        @Override
        public void run() {
            refreshTerritories();
            uiHandler.postDelayed(this, 20000);
        }
    };

    private void refreshTerritories() {
        ioExecutor.execute(() -> {
            try {
                ServerConfig config = ServerConfig.load(this);
                if (config.serverUrl == null || config.serverUrl.isEmpty()) return;
                URL url = new URL(config.serverUrl + "/api/territories");
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(5000);
                try {
                    int code = conn.getResponseCode();
                    if (code != 200) return;
                    String body = readAll(conn.getInputStream());
                    JSONArray arr = new JSONArray(body);

                    List<Polygon> polys = new ArrayList<>();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        double lat = o.getDouble("latitude");
                        double lon = o.getDouble("longitude");
                        String owner = o.getString("owner");
                        double score = o.getDouble("score");

                        Polygon p = new Polygon(mapView);
                        JSONArray boundary = o.optJSONArray("boundary");
                        if (boundary != null && boundary.length() >= 6) {
                            p.setPoints(parseBoundary(boundary));
                        } else {
                            p.setPoints(hexagonAround(new GeoPoint(lat, lon), TERRITORY_RADIUS_M));
                        }
                        p.setFillColor(colorForOwner(owner));
                        p.setStrokeColor(0xFF000000);
                        p.setStrokeWidth(2f);
                        p.setTitle(owner);
                        p.setSnippet("cobertura: " + score);
                        p.setInfoWindow(new WifiInfoWindow(this, mapView));
                        polys.add(p);
                    }

                    final List<Polygon> toAdd = polys;
                    runOnUiThread(() -> {
                        mapView.getOverlays().removeAll(territoryPolygons);
                        territoryPolygons.clear();
                        // Los territorios deben quedar por debajo de las redes WiFi para no
                        // capturar el toque cuando el usuario quiere abrir una red.
                        mapView.getOverlays().addAll(0, toAdd);
                        territoryPolygons.addAll(toAdd);
                        mapView.invalidate();
                    });
                } finally {
                    conn.disconnect();
                }
            } catch (Exception e) {
                android.util.Log.w("Territorios", "error: " + e.getMessage());
            }
        });
    }

    private static String readAll(InputStream is) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8.name());
    }

    private static List<GeoPoint> hexagonAround(GeoPoint center, double radiusM) {
        double dLatPerM = 1.0 / 111320.0;
        double dLonPerM = 1.0 / (111320.0 * Math.cos(Math.toRadians(center.getLatitude())));
        List<GeoPoint> pts = new ArrayList<>(6);
        for (int i = 0; i < 6; i++) {
            double angle = Math.toRadians(i * 60.0);
            double dx = radiusM * Math.cos(angle);
            double dy = radiusM * Math.sin(angle);
            pts.add(new GeoPoint(center.getLatitude() + dy * dLatPerM,
                    center.getLongitude() + dx * dLonPerM));
        }
        return pts;
    }

    private static List<GeoPoint> parseBoundary(JSONArray boundary) throws Exception {
        List<GeoPoint> pts = new ArrayList<>(boundary.length());
        for (int i = 0; i < boundary.length(); i++) {
            JSONObject p = boundary.getJSONObject(i);
            pts.add(new GeoPoint(p.getDouble("latitude"), p.getDouble("longitude")));
        }
        return pts;
    }

    private static int colorForOwner(String name) {
        int h = 0;
        for (char c : String.valueOf(name).toCharArray()) {
            h = (h * 31 + c) % 360;
        }
        return android.graphics.Color.HSVToColor(150, new float[]{h, 0.7f, 0.45f});
    }

    // ---- WifiScanner.Listener ----

    @Override
    public void onScanDone(int apCount) {
        runOnUiThread(() -> {
            String msg = (scanning)
                    ? String.format(Locale.getDefault(), getString(R.string.scanning), apCount)
                    : getString(R.string.stopped);
            statusText.setText(msg);
        });
    }

    @Override
    public void onError(String message) {
        runOnUiThread(() -> {
            statusText.setText(message);
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        });
    }

    // ---- Renderizado del mapa ----

    private void refreshMap() {
        lastSummaries = SignalAggregator.aggregateByTrilateration(lastData,
                calibration.txPower, calibration.pathLossN);
        renderSummaries(lastSummaries);
        applyZoomFilter();
    }

    /**
     * En zonas con muchas redes muestra según el zoom: cuanto más lejos, menos
     * marcadores (priorizando los de mayor señal); al acercar, aparecen todos.
     */
    private void applyZoomFilter() {
        if (lastSummaries == null || lastSummaries.isEmpty()) return;

        double zoom = mapView.getZoomLevelDouble();
        int maxToShow = Math.min(lastSummaries.size(), countForZoom(zoom));

        // Ordena por señal descendente (más fuerte primero).
        java.util.List<WifiApSummary> sorted = new java.util.ArrayList<>(lastSummaries);
        sorted.sort((a, b) -> Double.compare(b.avgRssi, a.avgRssi));

        int shown = 0;
        for (WifiApSummary ap : sorted) {
            Marker marker = markerByBssid.get(ap.bssid);
            if (marker == null) continue;
            if (!matchesFilters(ap)) {
                marker.setEnabled(false);
            } else {
                shown++;
                marker.setEnabled(shown <= maxToShow);
            }
        }
        mapView.invalidate();
    }

    private boolean matchesFilters(WifiApSummary ap) {
        // El tri-estado: null es "sin datos de seguridad", y no entra ni en
        // "Abiertas" ni en "Protegidas". Lo clasifica con el mismo criterio que
        // el servidor, así la app y la web no discrepan sobre la misma red.
        if (filterType == 1 && ap.open == null) return false;
        if (filterType == 1 && !ap.open) return false;
        if (filterType == 2 && ap.open == null) return false;
        if (filterType == 2 && ap.open) return false;
        if (filterType == 3 && ap.open != null) return false;
        if (filterBand == 1 && ap.band != 1) return false;
        if (filterBand == 2 && ap.band != 2) return false;
        if (filterBand == 3 && ap.band != 3) return false;
        if (ap.avgRssi < filterMinSignal) return false;
        if (hiddenNetworkNames.contains(normalizeNetworkName(nameFor(ap)))) return false;
        return true;
    }

    private int countForZoom(double zoom) {
        if (zoom >= 17) return 200;  // todas
        if (zoom >= 15) return 40;
        if (zoom >= 13) return 20;
        if (zoom >= 11) return 12;
        return 6;
    }

    private void renderSummaries(List<WifiApSummary> summaries) {
        if (summaries == null) return;

        java.util.Set<String> current = new java.util.HashSet<>();

        for (WifiApSummary ap : summaries) {
            current.add(ap.bssid);
            GeoPoint point = new GeoPoint(ap.avgLatitude, ap.avgLongitude);

            Marker marker = markerByBssid.get(ap.bssid);
            if (marker == null) {
                // Red nueva: crea el marcador y dispara un pulso suave.
                marker = new Marker(mapView);
                marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER);
                marker.setInfoWindow(new WifiInfoWindow(this, mapView));
                mapView.getOverlays().add(marker);
                markerByBssid.put(ap.bssid, marker);

                PulseOverlay pulse = new PulseOverlay(mapView, point,
                        ContextCompat.getColor(this, colorResForSignal(ap.avgRssi)));
                mapView.getOverlays().add(pulse);
                pulse.start();
            }

            marker.setPosition(point);
            marker.setIcon(ContextCompat.getDrawable(this, colorForSignal(ap.avgRssi)));
            marker.setTitle(nameFor(ap));
            marker.setSnippet(String.format(Locale.getDefault(),
                    "Señal: %.0f dBm  ·  Muestras: %d", ap.avgRssi, ap.samples));
        }

        // Elimina marcadores de redes que ya no existen (p. ej. tras borrar datos).
        java.util.Iterator<java.util.Map.Entry<String, Marker>> it =
                markerByBssid.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<String, Marker> e = it.next();
            if (!current.contains(e.getKey())) {
                mapView.getOverlays().remove(e.getValue());
                it.remove();
            }
        }
        mapView.invalidate();
    }

    private int colorResForSignal(double rssi) {
        if (rssi >= -60) return R.color.signal_strong;
        if (rssi >= -75) return R.color.signal_good;
        return R.color.signal_weak;
    }

    private String nameFor(WifiApSummary ap) {
        if (ap.ssid != null && !ap.ssid.isEmpty()) return ap.ssid;
        return ap.bssid;
    }

    private int colorForSignal(double rssi) {
        if (rssi >= -60) return R.drawable.marker_strong;   // verde
        if (rssi >= -75) return R.drawable.marker_good;     // amarillo
        return R.drawable.marker_weak;                      // rojo
    }

    // ---- Menú y exportación ----

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main_menu, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_export_csv) {
            export(ExportType.CSV);
            return true;
        } else if (id == R.id.action_export_kml) {
            export(ExportType.KML);
            return true;
        } else if (id == R.id.action_clear) {
            ioExecutor.execute(() -> database.wifiDao().clearAll());
            return true;
        } else if (id == R.id.action_calibrate) {
            showCalibrationDialog();
            return true;
        } else if (id == R.id.action_server) {
            showServerDialog();
            return true;
        } else if (id == R.id.action_filter) {
            showFilterDialog();
            return true;
        } else if (id == R.id.action_search) {
            showSearchDialog();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void showSearchDialog() {
        if (lastSummaries == null || lastSummaries.isEmpty()) {
        Toast.makeText(this, "Todavía no mapeaste ninguna red", Toast.LENGTH_SHORT).show();
            return;
        }
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for (WifiApSummary ap : lastSummaries) {
            String n = nameFor(ap);
            if (n != null && !n.isEmpty()) names.add(n);
        }
        String[] arr = names.toArray(new String[0]);

        android.widget.AutoCompleteTextView input =
                new android.widget.AutoCompleteTextView(this);
        input.setHint("Nombre de la red");
        input.setAdapter(new android.widget.ArrayAdapter<>(this,
                android.R.layout.simple_dropdown_item_1line, arr));

        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("Buscar red")
                .setMessage("Elegí una red para ir a su ubicación en el mapa.")
                .setView(input)
                .setPositiveButton("Ir", (d, w) -> {
                    String query = input.getText().toString().trim();
                    gotoNetwork(query);
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void gotoNetwork(String query) {
        if (query.isEmpty()) return;
        for (WifiApSummary ap : lastSummaries) {
            if (nameFor(ap).equalsIgnoreCase(query)) {
                GeoPoint p = new GeoPoint(ap.avgLatitude, ap.avgLongitude);
                mapView.getController().animateTo(p);
                Marker marker = markerByBssid.get(ap.bssid);
                if (marker != null) {
                    marker.setEnabled(true);
                    marker.showInfoWindow();
                }
                return;
            }
        }
        Toast.makeText(this, "Red no encontrada", Toast.LENGTH_SHORT).show();
    }

    private void showFilterDialog() {
        android.widget.Spinner type = new android.widget.Spinner(this);
        android.widget.Spinner band = new android.widget.Spinner(this);
        android.widget.Spinner signal = new android.widget.Spinner(this);
        android.widget.EditText hiddenNames = new android.widget.EditText(this);

        android.widget.ArrayAdapter<CharSequence> ta =
                android.widget.ArrayAdapter.createFromResource(this,
                        R.array.filter_type, android.R.layout.simple_spinner_dropdown_item);
        android.widget.ArrayAdapter<CharSequence> ba =
                android.widget.ArrayAdapter.createFromResource(this,
                        R.array.filter_band, android.R.layout.simple_spinner_dropdown_item);
        android.widget.ArrayAdapter<CharSequence> sa =
                android.widget.ArrayAdapter.createFromResource(this,
                        R.array.filter_signal, android.R.layout.simple_spinner_dropdown_item);
        type.setAdapter(ta);
        band.setAdapter(ba);
        signal.setAdapter(sa);

        type.setSelection(filterType);
        band.setSelection(filterBand);
        int sigIdx = filterMinSignal == -200 ? 0
                : (filterMinSignal == -80 ? 1 : (filterMinSignal == -70 ? 2 : 3));
        signal.setSelection(sigIdx);
        hiddenNames.setHint("SSID a ocultar, separados por coma o línea");
        hiddenNames.setMinLines(2);
        hiddenNames.setMaxLines(4);
        hiddenNames.setText(formatHiddenNames());

        android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
        layout.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        layout.setPadding(pad, pad, pad, 0);
        layout.addView(label("Tipo de red"));
        layout.addView(type);
        layout.addView(label("Banda"));
        layout.addView(band);
        layout.addView(label("Señal mínima"));
        layout.addView(signal);
        layout.addView(label("Ocultar redes por nombre"));
        layout.addView(hiddenNames);

        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("Filtros de red")
                .setView(layout)
                .setPositiveButton("Aplicar", (d, w) -> {
                    filterType = type.getSelectedItemPosition();
                    filterBand = band.getSelectedItemPosition();
                    int[] sigVals = {-200, -80, -70, -60};
                    filterMinSignal = sigVals[signal.getSelectedItemPosition()];
                    hiddenNetworkNames.clear();
                    hiddenNetworkNames.addAll(parseHiddenNames(
                            hiddenNames.getText().toString()));
                    applyZoomFilter();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private String formatHiddenNames() {
        java.util.List<String> names = new java.util.ArrayList<>(hiddenNetworkNames);
        java.util.Collections.sort(names);
        return String.join(", ", names);
    }

    private java.util.Set<String> parseHiddenNames(String raw) {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (String part : raw.split("[,\\n]")) {
            String normalized = normalizeNetworkName(part);
            if (!normalized.isEmpty()) names.add(normalized);
        }
        return names;
    }

    private String normalizeNetworkName(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    private android.widget.TextView label(String text) {
        android.widget.TextView tv = new android.widget.TextView(this);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTextColor(0xFF666666);
        tv.setPadding(0, (int) (12 * getResources().getDisplayMetrics().density), 0, 4);
        return tv;
    }

    private void showServerDialog() {
        ServerConfig config = ServerConfig.load(this);

        android.widget.EditText urlInput = new android.widget.EditText(this);
        urlInput.setHint("URL del servidor, ej. http://192.168.0.12:8080");
        urlInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setText(config.serverUrl);

        android.widget.EditText userInput = new android.widget.EditText(this);
        userInput.setHint("Usuario");
        userInput.setText(config.username);

        android.widget.EditText passInput = new android.widget.EditText(this);
        passInput.setHint("Contraseña");
        passInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passInput.setText(config.password);

        android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
        layout.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        layout.setPadding(pad, pad, pad, 0);
        layout.addView(urlInput);
        layout.addView(userInput);
        layout.addView(passInput);

        String status = config.hasToken()
                ? "Sesión activa como \"" + config.username + "\"."
                : "Sin sesión. Conectate para subir datos.";
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("Conectar al servidor")
                .setMessage(status)
                .setView(layout)
                .setPositiveButton("Conectar", (d, w) -> {
                    String url = urlInput.getText().toString().trim();
                    String user = userInput.getText().toString().trim();
                    String pass = passInput.getText().toString();
                    connect(url, user, pass);
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void connect(final String url, final String user, final String pass) {
        if (url.isEmpty() || user.isEmpty() || pass.isEmpty()) {
            Toast.makeText(this, "Completá URL, usuario y contraseña", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "Conectando…", Toast.LENGTH_SHORT).show();
        ioExecutor.execute(() -> {
            try {
                String token = AuthClient.loginOrRegister(url, user, pass);
                ServerConfig c = new ServerConfig();
                c.serverUrl = url;
                c.username = user;
                c.password = pass;
                c.token = token;
                c.streaming = true;
                c.save(MainActivity.this);
                runOnUiThread(() -> {
                    Toast.makeText(MainActivity.this,
                            "Conectado como \"" + user + "\"", Toast.LENGTH_LONG).show();
                    updateStreamButton();
                });
                syncUploader.syncAll(); // sube lo pendiente al conectar
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "No se pudo conectar: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showCalibrationDialog() {
        android.widget.EditText txInput = new android.widget.EditText(this);
        txInput.setHint("Señal a 1 m (dBm), ej. -45");
        txInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
                | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        txInput.setText(String.valueOf(calibration.txPower));

        android.widget.EditText nInput = new android.widget.EditText(this);
        nInput.setHint("Exponente n (interiores ≈ 2.5)");
        nInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        nInput.setText(String.valueOf(calibration.pathLossN));

        android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
        layout.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        layout.setPadding(pad, pad, pad, 0);
        layout.addView(txInput);
        layout.addView(nInput);

        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("Calibración del modelo")
                .setMessage("Ajusta los parámetros de propagación para mejorar la trilateración.")
                .setView(layout)
                .setPositiveButton("Guardar", (d, w) -> {
                    calibration.txPower = parse(txInput.getText().toString(),
                            Calibration.DEFAULT_TX_POWER, -60, -30);
                    calibration.pathLossN = parse(nInput.getText().toString(),
                            Calibration.DEFAULT_PATH_LOSS_N, 1.5, 4.0);
                    calibration.save(this);
                    refreshMap();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private double parse(String text, double def, double min, double max) {
        try {
            double v = Double.parseDouble(text.trim());
            return Math.max(min, Math.min(max, v));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private enum ExportType { CSV, KML }

    private void export(ExportType type) {
        Toast.makeText(this, "Generando…", Toast.LENGTH_SHORT).show();
        ioExecutor.execute(() -> {
            try {
                java.util.List<WifiApSummary> aps =
                        SignalAggregator.aggregateByTrilateration(database.wifiDao().getAll(),
                                calibration.txPower, calibration.pathLossN);
                File dir = new File(getCacheDir(), "exports");
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                // Se exporta lo mismo que muestra el mapa: los filtros de tipo,
                // banda, señal y redes ocultas, pero no el recorte por zoom.
                java.util.List<WifiApSummary> visibles = new java.util.ArrayList<>();
                for (WifiApSummary ap : aps) {
                    if (matchesFilters(ap)) visibles.add(ap);
                }
                File file = (type == ExportType.CSV)
                        ? Exporter.toCsv(dir, visibles)
                        : Exporter.toKml(dir, visibles);
                runOnUiThread(() -> share(file));
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this,
                        "Error al exportar: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void share(File file) {
        Uri uri = FileProvider.getUriForFile(this,
                getPackageName() + ".fileprovider", file);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("application/octet-stream");
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.setClipData(android.content.ClipData.newUri(
                getContentResolver(), file.getName(), uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, "Compartir " + file.getName()));
    }

    @Override
    protected void onDestroy() {
        uiHandler.removeCallbacksAndMessages(null);
        // No se detiene el escáner aquí: lo gobierna el ScanService en primer plano.
        if (!scanner.isRunning()) {
            scanner.stop();
        }
        ioExecutor.shutdown();
        super.onDestroy();
    }
}
