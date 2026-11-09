package com.bikenfc.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.NotificationCompat
import java.text.SimpleDateFormat
import java.util.*
import org.json.JSONArray
import org.json.JSONObject

data class TripPoint(
    val latitude: Double,
    val longitude: Double,
    val altitude: Double = 0.0,
    val speedKmh: Float = 0f,
    val timestampMs: Long = System.currentTimeMillis()
)

data class TripRecord(
    val id: String = UUID.randomUUID().toString(),
    val startTimeMs: Long,
    val endTimeMs: Long,
    val totalDistanceKm: Double,
    val avgSpeedKmh: Double,
    val points: List<TripPoint>
)

class TripRepository(private val context: Context) {
    private var currentScope: String = "global"
    private var prefs: SharedPreferences =
        context.getSharedPreferences("trips_prefs_$currentScope", Context.MODE_PRIVATE)

    fun setDeviceScope(deviceAddressOrName: String?) {
        val newScope = deviceAddressOrName?.trim()?.lowercase()?.replace(":", "")?.replace(" ", "_")
            ?.takeIf { it.isNotBlank() } ?: "global"
        if (currentScope == newScope) return
        currentScope = newScope
        prefs = context.getSharedPreferences("trips_prefs_$currentScope", Context.MODE_PRIVATE)
    }

    fun getTrips(): List<TripRecord> {
        val jsonStr = prefs.getString("trips_json", null) ?: return emptyList()
        val list = mutableListOf<TripRecord>()
        try {
            val array = JSONArray(jsonStr)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val pointsArray = obj.optJSONArray("points") ?: JSONArray()
                val points = mutableListOf<TripPoint>()
                for (j in 0 until pointsArray.length()) {
                    val pObj = pointsArray.getJSONObject(j)
                    points.add(
                        TripPoint(
                            latitude = pObj.getDouble("lat"),
                            longitude = pObj.getDouble("lng"),
                            altitude = pObj.optDouble("alt", 0.0),
                            speedKmh = pObj.optDouble("spd", 0.0).toFloat(),
                            timestampMs = pObj.optLong("ts", 0L)
                        )
                    )
                }
                list.add(
                    TripRecord(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        startTimeMs = obj.getLong("startTimeMs"),
                        endTimeMs = obj.getLong("endTimeMs"),
                        totalDistanceKm = obj.getDouble("totalDistanceKm"),
                        avgSpeedKmh = obj.optDouble("avgSpeedKmh", 0.0),
                        points = points
                    )
                )
            }
        } catch (_: Exception) {}
        return list.sortedByDescending { it.startTimeMs }
    }

    fun saveTrip(trip: TripRecord) {
        val list = getTrips().toMutableList()
        list.add(trip)
        saveAllTrips(list)
    }

    fun deleteTrip(id: String) {
        val list = getTrips().filterNot { it.id == id }
        saveAllTrips(list)
    }

    private fun saveAllTrips(list: List<TripRecord>) {
        val array = JSONArray()
        list.forEach { item ->
            val obj = JSONObject().apply {
                put("id", item.id)
                put("startTimeMs", item.startTimeMs)
                put("endTimeMs", item.endTimeMs)
                put("totalDistanceKm", item.totalDistanceKm)
                put("avgSpeedKmh", item.avgSpeedKmh)
                val pointsArray = JSONArray()
                item.points.forEach { p ->
                    val pObj = JSONObject().apply {
                        put("lat", p.latitude)
                        put("lng", p.longitude)
                        put("alt", p.altitude)
                        put("spd", p.speedKmh)
                        put("ts", p.timestampMs)
                    }
                    pointsArray.put(pObj)
                }
                put("points", pointsArray)
            }
            array.put(obj)
        }
        prefs.edit().putString("trips_json", array.toString()).apply()
    }
}

class TripService : Service(), LocationListener {
    private var locationManager: LocationManager? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_START_TRIP) {
            startTripTracking()
        } else if (action == ACTION_STOP_TRIP) {
            stopTripTracking()
        }
        return START_STICKY
    }

    private fun startTripTracking() {
        isRecordingState.value = true
        startTimeMsState.longValue = System.currentTimeMillis()
        pointsState.clear()
        distanceKmState.doubleValue = 0.0

        val notification = createNotification("Trip Recording Active (0.0 km)")
        startForeground(NOTIFICATION_ID, notification)

        try {
            locationManager?.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                1000L, // check every 1 sec
                12f,   // min 12 meters movement
                this
            )
            locationManager?.requestLocationUpdates(
                LocationManager.NETWORK_PROVIDER,
                2000L,
                12f,
                this
            )
        } catch (_: SecurityException) {}
    }

    private fun stopTripTracking() {
        try {
            locationManager?.removeUpdates(this)
        } catch (_: SecurityException) {}

        isRecordingState.value = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onLocationChanged(location: Location) {
        // 1. Filter out inaccurate GPS readings (error radius > 25m)
        if (location.hasAccuracy() && location.accuracy > 25f) {
            return
        }

        val speedKmh = (location.speed * 3.6f).coerceAtLeast(0f)
        val lastPoint = pointsState.lastOrNull()

        if (lastPoint != null) {
            val results = FloatArray(1)
            Location.distanceBetween(
                lastPoint.latitude, lastPoint.longitude,
                location.latitude, location.longitude,
                results
            )
            val distMeters = results[0]
            val timeDiffSec = ((location.time - lastPoint.timestampMs) / 1000.0).coerceAtLeast(0.1)
            val calcSpeedKmh = (distMeters / timeDiffSec) * 3.6

            // 2. Hybrid Movement Filter: Require >= 12m distance AND speed >= 2.0 km/h
            if (distMeters < 12f || (speedKmh < 2.0f && calcSpeedKmh < 2.0)) {
                return
            }

            // 3. Teleportation Filter: Ignore impossible jumps (> 150 km/h)
            if (calcSpeedKmh > 150.0) {
                return
            }

            val addedKm = distMeters / 1000.0
            distanceKmState.doubleValue += addedKm
        }

        val newPoint = TripPoint(
            latitude = location.latitude,
            longitude = location.longitude,
            altitude = location.altitude,
            speedKmh = speedKmh,
            timestampMs = location.time
        )

        pointsState.add(newPoint)
        updateNotification("Trip Active: %.2f km".format(distanceKmState.doubleValue))
    }

    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Trip Tracking Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun createNotification(contentText: String) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Honda Beat Trip Tracker")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            manager.notify(NOTIFICATION_ID, createNotification(contentText))
        }
    }

    companion object {
        const val ACTION_START_TRIP = "com.bikenfc.app.ACTION_START_TRIP"
        const val ACTION_STOP_TRIP = "com.bikenfc.app.ACTION_STOP_TRIP"
        private const val CHANNEL_ID = "trip_service_channel"
        private const val NOTIFICATION_ID = 2001

        val isRecordingState = mutableStateOf(false)
        val startTimeMsState = mutableLongStateOf(0L)
        val distanceKmState = mutableDoubleStateOf(0.0)
        val pointsState = mutableStateListOf<TripPoint>()
    }
}

private fun createMapMarkerDrawable(context: Context, label: String, backgroundColor: Int): android.graphics.drawable.BitmapDrawable {
    val density = context.resources.displayMetrics.density
    val width = (42 * density).toInt()
    val height = (42 * density).toInt()
    val bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)

    val bgPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = backgroundColor
        style = android.graphics.Paint.Style.FILL
    }
    canvas.drawCircle(width / 2f, height / 2f, width / 2f - (2 * density), bgPaint)

    val borderPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    canvas.drawCircle(width / 2f, height / 2f, width / 2f - (2 * density), borderPaint)

    val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textSize = 9.5f * density
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        textAlign = android.graphics.Paint.Align.CENTER
    }
    val textY = (height / 2f) - ((textPaint.descent() + textPaint.ascent()) / 2f)
    canvas.drawText(label, width / 2f, textY, textPaint)

    return android.graphics.drawable.BitmapDrawable(context.resources, bitmap)
}

@Composable
fun OsmMapView(
    points: List<TripPoint>,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        org.osmdroid.config.Configuration.getInstance().userAgentValue = context.packageName
    }

    AndroidView(
        factory = { ctx ->
            org.osmdroid.views.MapView(ctx).apply {
                setTileSource(org.osmdroid.tileprovider.tilesource.TileSourceFactory.MAPNIK)
                setMultiTouchControls(true)
                zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.ALWAYS)
            }
        },
        update = { mapView ->
            mapView.overlays.clear()
            if (points.isNotEmpty()) {
                val geoPoints = points.map { org.osmdroid.util.GeoPoint(it.latitude, it.longitude) }

                val polyline = org.osmdroid.views.overlay.Polyline(mapView).apply {
                    setPoints(geoPoints)
                    outlinePaint.color = android.graphics.Color.RED
                    outlinePaint.strokeWidth = 8f
                }
                mapView.overlays.add(polyline)

                val greenColor = android.graphics.Color.parseColor("#2E7D32")
                val redColor = android.graphics.Color.parseColor("#D32F2F")

                val startMarker = org.osmdroid.views.overlay.Marker(mapView).apply {
                    position = geoPoints.first()
                    title = "Start Location"
                    icon = createMapMarkerDrawable(context, "START", greenColor)
                    setAnchor(org.osmdroid.views.overlay.Marker.ANCHOR_CENTER, org.osmdroid.views.overlay.Marker.ANCHOR_CENTER)
                }
                mapView.overlays.add(startMarker)

                if (points.size > 1) {
                    val endMarker = org.osmdroid.views.overlay.Marker(mapView).apply {
                        position = geoPoints.last()
                        title = "Stop Location"
                        icon = createMapMarkerDrawable(context, "STOP", redColor)
                        setAnchor(org.osmdroid.views.overlay.Marker.ANCHOR_CENTER, org.osmdroid.views.overlay.Marker.ANCHOR_CENTER)
                    }
                    mapView.overlays.add(endMarker)
                }

                mapView.controller.setZoom(15.0)
                mapView.controller.setCenter(geoPoints.last())
            }
            mapView.invalidate()
        },
        modifier = modifier
    )
}

@Composable
fun TripScreen(
    repository: TripRepository,
    deviceName: String,
    connected: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isRecording = TripService.isRecordingState.value
    val startTimeMs = TripService.startTimeMsState.longValue
    val currentDistanceKm = TripService.distanceKmState.doubleValue
    val livePoints = TripService.pointsState

    var trips by remember { mutableStateOf(repository.getTrips()) }
    var selectedSummaryTrip by remember { mutableStateOf<TripRecord?>(null) }

    var currentTimeMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(isRecording) {
        while (isRecording) {
            kotlinx.coroutines.delay(1000)
            currentTimeMs = System.currentTimeMillis()
        }
    }

    val elapsedSeconds = if (isRecording && startTimeMs > 0) {
        ((currentTimeMs - startTimeMs) / 1000).coerceAtLeast(0)
    } else 0L

    val durationFormatted = "%02d:%02d:%02d".format(
        elapsedSeconds / 3600,
        (elapsedSeconds % 3600) / 60,
        elapsedSeconds % 60
    )

    val movingLivePoints = livePoints.filter { it.speedKmh >= 2.0f }
    val avgSpeed = if (movingLivePoints.isNotEmpty()) {
        movingLivePoints.map { it.speedKmh.toDouble() }.average()
    } else {
        val elapsedHours = elapsedSeconds / 3600.0
        if (elapsedHours > 0) currentDistanceKm / elapsedHours else 0.0
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        ConnectionChip(deviceName, connected)

        // --- Active Trip Control Card ---
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.DirectionsBike, null, tint = BrandRed)
                        Text("Trip Recorder", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    if (isRecording) {
                        Text("🔴 LIVE", color = BrandRed, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("Duration", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(durationFormatted, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    Column {
                        Text("Distance", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("%.2f km".format(currentDistanceKm), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("Avg Speed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("%.1f km/h".format(avgSpeed), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                }

                if (isRecording) {
                    Button(
                        onClick = {
                            val stopIntent = Intent(context, TripService::class.java).apply {
                                action = TripService.ACTION_STOP_TRIP
                            }
                            context.startService(stopIntent)

                            val endTime = System.currentTimeMillis()
                            val pointsList = livePoints.toList()
                            val totalDist = currentDistanceKm
                            val movingPoints = pointsList.filter { it.speedKmh >= 2.0f }
                            val finalAvgSpeed = if (movingPoints.isNotEmpty()) {
                                movingPoints.map { it.speedKmh.toDouble() }.average()
                            } else {
                                val durationHours = (endTime - startTimeMs) / (1000.0 * 3600.0)
                                if (durationHours > 0) totalDist / durationHours else 0.0
                            }

                            val newTrip = TripRecord(
                                startTimeMs = startTimeMs,
                                endTimeMs = endTime,
                                totalDistanceKm = totalDist,
                                avgSpeedKmh = finalAvgSpeed,
                                points = pointsList
                            )
                            repository.saveTrip(newTrip)
                            trips = repository.getTrips()
                            selectedSummaryTrip = newTrip
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BrandRed)
                    ) {
                        Icon(Icons.Default.Stop, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Stop & Save Trip", fontWeight = FontWeight.Bold)
                    }
                } else {
                    Button(
                        onClick = {
                            val startIntent = Intent(context, TripService::class.java).apply {
                                action = TripService.ACTION_START_TRIP
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                context.startForegroundService(startIntent)
                            } else {
                                context.startService(startIntent)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Ok)
                    ) {
                        Icon(Icons.Default.PlayArrow, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Start New Trip", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // --- Trip History Card ---
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Trip History", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                if (trips.isEmpty()) {
                    Text(
                        "No recorded trips yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    val sdf = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())
                    trips.forEachIndexed { index, trip ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(sdf.format(Date(trip.startTimeMs)), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "%.2f km • %d mins • %.1f km/h".format(
                                        trip.totalDistanceKm,
                                        ((trip.endTimeMs - trip.startTimeMs) / 60000).coerceAtLeast(1),
                                        trip.avgSpeedKmh
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row {
                                IconButton(onClick = { GpxExporter.shareGpxFile(context, trip) }) {
                                    Icon(Icons.Default.Share, contentDescription = "Export GPX", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { selectedSummaryTrip = trip }) {
                                    Icon(Icons.Default.Map, contentDescription = "View Map", tint = BrandRed)
                                }
                                IconButton(onClick = {
                                    repository.deleteTrip(trip.id)
                                    trips = repository.getTrips()
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete Trip", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // --- Trip Summary & OpenStreetMap Dialog ---
    selectedSummaryTrip?.let { trip ->
        val sdf = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())
        val durationMins = ((trip.endTimeMs - trip.startTimeMs) / 60000).coerceAtLeast(1)

        AlertDialog(
            onDismissRequest = { selectedSummaryTrip = null },
            title = { Text("Trip Summary") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(sdf.format(Date(trip.startTimeMs)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("Distance", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("%.2f km".format(trip.totalDistanceKm), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        }
                        Column {
                            Text("Duration", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("%d mins".format(durationMins), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        }
                        Column {
                            Text("Avg Speed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("%.1f km/h".format(trip.avgSpeedKmh), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        }
                    }

                    // OpenStreetMap View
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(240.dp)
                            .clip(RoundedCornerShape(12.dp))
                    ) {
                        if (trip.points.isNotEmpty()) {
                            OsmMapView(
                                points = trip.points,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(
                                modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("No GPS route points recorded", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { GpxExporter.shareGpxFile(context, trip) },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Export GPX")
                    }
                    Button(
                        onClick = { selectedSummaryTrip = null },
                        colors = ButtonDefaults.buttonColors(containerColor = BrandRed),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Close")
                    }
                }
            }
        )
    }
}
