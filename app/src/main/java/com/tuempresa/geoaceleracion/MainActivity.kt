package com.tuempresa.geoaceleracion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.json.JSONArray
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * MainActivity es la actividad principal que carga la interfaz de Jetpack Compose
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Cargamos la UI principal definida en Compose
        setContent {
            GeoShareApp()
        }
    }
}

/**
 * Composable principal que maneja la interfaz y la lógica de la app
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GeoShareApp() {
    val context = LocalContext.current

    // Cliente de ubicación de Google para obtener la posición GPS
    val fusedLocationClient = LocationServices.getFusedLocationProviderClient(context)

    // Estado de la ubicación actual
    var location by remember { mutableStateOf<LatLng?>(null) }

    // Lista de puntos del recorrido
    val pathPoints = remember { mutableStateListOf<LatLng>() }

    // Estado de seguimiento (activo o detenido)
    var isTracking by remember { mutableStateOf(false) }

    // Última ubicación agregada para evitar duplicados
    var lastAddedLocation by remember { mutableStateOf<Location?>(null) }

    // Variables para búsqueda de lugares y rutas
    var searchQuery by remember { mutableStateOf("") }
    var routeDestination by remember { mutableStateOf<LatLng?>(null) }

    // Datos de sensores
    var accelerometerData by remember { mutableStateOf(FloatArray(3) { 0f }) }
    var stepCount by remember { mutableStateOf(0) }
    var speed by remember { mutableStateOf(0f) }

    // Identificador único del dispositivo Android
    val deviceId = remember { Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) }

    // Configuración de sensores
    val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    val accelerometerSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val stepCounterSensor = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)

    /**
     * Listener de sensores usando DisposableEffect para registrar y desregistrar
     */
    DisposableEffect(Unit) {
        // Listener acelerómetro
        val accelerometerListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                accelerometerData = event.values.clone() // Captura X, Y, Z en m/s²
            }
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
        }

        // Listener contador de pasos
        val stepCounterListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                stepCount = event.values[0].toInt()
            }
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
        }

        // Registrar sensores
        sensorManager.registerListener(
            accelerometerListener,
            accelerometerSensor,
            SensorManager.SENSOR_DELAY_NORMAL
        )
        sensorManager.registerListener(
            stepCounterListener,
            stepCounterSensor,
            SensorManager.SENSOR_DELAY_NORMAL
        )

        // Limpiar al salir del Composable
        onDispose {
            sensorManager.unregisterListener(accelerometerListener)
            sensorManager.unregisterListener(stepCounterListener)
        }
    }

    /**
     * Lanzadores para permisos de ubicación y actividad física
     */
    val locationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            // Si se otorga el permiso, iniciamos las actualizaciones de ubicación
            startLocationUpdates(fusedLocationClient) { loc ->
                location = LatLng(loc.latitude, loc.longitude)
                speed = loc.speed
                // Si está activo el seguimiento, guardamos puntos
                if (isTracking) {
                    if (lastAddedLocation == null || loc.distanceTo(lastAddedLocation!!) > 1) {
                        pathPoints.add(location!!)
                        compartirUbicacionAWS(
                            loc.latitude,
                            loc.longitude,
                            deviceId,
                            accelerometerData,
                            stepCount,
                            speed
                        )
                        lastAddedLocation = loc
                    }
                }
            }
        }
    }

    val activityLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            // Manejar caso en que no se otorga permiso de actividad física
        }
    }

    /**
     * Pedimos permisos automáticamente al iniciar
     */
    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            startLocationUpdates(fusedLocationClient) { loc ->
                location = LatLng(loc.latitude, loc.longitude)
                speed = loc.speed
                if (isTracking) {
                    if (lastAddedLocation == null || loc.distanceTo(lastAddedLocation!!) > 1) {
                        pathPoints.add(location!!)
                        compartirUbicacionAWS(
                            loc.latitude,
                            loc.longitude,
                            deviceId,
                            accelerometerData,
                            stepCount,
                            speed
                        )
                        lastAddedLocation = loc
                    }
                }
            }
        } else {
            locationLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
            activityLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
        }
    }

    /**
     * UI principal con Scaffold
     */
    Scaffold(
        topBar = { TopAppBar(title = { Text("GeoShare - Mi ubicación") }) }
    ) { padding ->
        Box(modifier = Modifier.padding(padding)) {
            if (location != null) {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {

                    // Campo de búsqueda
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("Buscar lugar o dirección") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = {
                            if (searchQuery.isNotEmpty()) {
                                buscarLugar(searchQuery) { result ->
                                    routeDestination = result?.let { LatLng(it.latitude, it.longitude) }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Buscar") }

                    // Mostrar datos de sensores
                    Text(
                        text = "Acelerómetro: X=${accelerometerData[0]}, Y=${accelerometerData[1]}, Z=${accelerometerData[2]} m/s²",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                    Text(
                        text = "Contador de pasos: $stepCount",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                    Text(
                        text = "Velocidad: ${String.format("%.2f", speed)} m/s",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )

                    // WebView para mostrar el mapa desde el servidor Node.js + Leaflet
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                webViewClient = WebViewClient()
                                settings.javaScriptEnabled = true
                                loadUrl("http://18.222.185.150/") // URL de tu servidor
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // Botón para iniciar/detener seguimiento
                    Button(
                        onClick = {
                            isTracking = !isTracking
                            if (isTracking && location != null) {
                                pathPoints.clear()
                                val currentLoc = Location("").apply {
                                    latitude = location!!.latitude
                                    longitude = location!!.longitude
                                }
                                pathPoints.add(location!!)
                                compartirUbicacionAWS(
                                    location!!.latitude,
                                    location!!.longitude,
                                    deviceId,
                                    accelerometerData,
                                    stepCount,
                                    speed
                                )
                                lastAddedLocation = currentLoc
                            } else {
                                lastAddedLocation = null
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (isTracking) "Detener seguimiento" else "Iniciar seguimiento") }

                    // Botón para calcular ruta si hay destino
                    if (routeDestination != null) {
                        Button(
                            onClick = {
                                calcularRuta(location!!, routeDestination!!) { route ->
                                    CoroutineScope(Dispatchers.IO).launch {
                                        enviarRutaAWS(route)
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Calcular ruta") }
                    }

                    if (isTracking) {
                        Text("Seguimiento activo", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    Text("Obteniendo ubicación...")
                }
            }
        }
    }
}

/**
 * Clase simple para almacenar latitud y longitud
 */
data class LatLng(val latitude: Double, val longitude: Double)

/**
 * Inicia las actualizaciones de ubicación con FusedLocationProviderClient
 */
fun startLocationUpdates(fusedLocationClient: FusedLocationProviderClient, callback: (Location) -> Unit) {
    val locationRequest = LocationRequest.create().apply {
        interval = 3000 // cada 3s
        fastestInterval = 1000 // mínimo 1s
        priority = LocationRequest.PRIORITY_HIGH_ACCURACY
    }

    val locationCallback = object : LocationCallback() {
        override fun onLocationResult(locationResult: LocationResult) {
            locationResult.lastLocation?.let { callback(it) }
        }
    }

    try {
        fusedLocationClient.requestLocationUpdates(locationRequest, locationCallback, null)
    } catch (e: SecurityException) {
        e.printStackTrace()
    }
}

/**
 * Función para enviar la ubicación al servidor Node.js
 */
fun compartirUbicacionAWS(lat: Double, lng: Double, deviceId: String, accelerometerData: FloatArray, stepCount: Int, speed: Float) {
    val client = OkHttpClient()
    val url = "http://18.222.185.150/ubicacion"

    try {
        val json = JSONObject().apply {
            put("lat", lat)
            put("lng", lng)
            put("deviceId", deviceId)
            put("accelerometer", JSONArray().apply {
                put(accelerometerData[0].toDouble())
                put(accelerometerData[1].toDouble())
                put(accelerometerData[2].toDouble())
            })
            put("stepCount", stepCount)
            put("speed", speed.toDouble())
        }

        val body = json.toString().toRequestBody("application/json".toMediaType())
        CoroutineScope(Dispatchers.IO).launch {
            try {
                client.newCall(Request.Builder().url(url).post(body).build()).execute().use { response ->
                    println("Respuesta AWS: ${response.code}")
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    } catch (e: Exception) {
        e.printStackTrace()
    }
}

/**
 * Busca un lugar usando Nominatim (OpenStreetMap)
 */
fun buscarLugar(query: String, callback: (LatLng?) -> Unit) {
    val client = OkHttpClient()
    val url = "https://nominatim.openstreetmap.org/search?q=$query&format=json&limit=1"

    CoroutineScope(Dispatchers.IO).launch {
        try {
            val request = Request.Builder().url(url).header("User-Agent", "GeoShareApp/1.0").build()
            client.newCall(request).execute().use { response ->
                val jsonString = response.body?.string() ?: "[]"
                val results = JSONArray(jsonString)
                if (results.length() > 0) {
                    val result = results.getJSONObject(0)
                    callback(LatLng(result.getDouble("lat"), result.getDouble("lon")))
                } else {
                    callback(null)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            callback(null)
        }
    }
}

/**
 * Calcula ruta entre dos puntos usando OSRM
 */
fun calcularRuta(start: LatLng, end: LatLng, callback: (List<LatLng>) -> Unit) {
    val client = OkHttpClient()
    val url = "http://router.project-osrm.org/route/v1/driving/${start.longitude},${start.latitude};${end.longitude},${end.latitude}?geometries=geojson"

    CoroutineScope(Dispatchers.IO).launch {
        try {
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                val json = JSONObject(response.body?.string() ?: "{}")
                val routes = json.getJSONArray("routes")
                if (routes.length() > 0) {
                    val geometry = routes.getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates")
                    val routePoints = mutableListOf<LatLng>()
                    for (i in 0 until geometry.length()) {
                        val coord = geometry.getJSONArray(i)
                        routePoints.add(LatLng(coord.getDouble(1), coord.getDouble(0)))
                    }
                    callback(routePoints)
                } else {
                    callback(emptyList())
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            callback(emptyList())
        }
    }
}

/**
 * Envía la ruta calculada al servidor Node.js
 */
fun enviarRutaAWS(route: List<LatLng>) {
    val client = OkHttpClient()
    val url = "http://18.222.185.150/ruta"

    val jsonArray = JSONArray()
    route.forEach { point ->
        val json = JSONObject().apply {
            put("lat", point.latitude)
            put("lng", point.longitude)
        }
        jsonArray.put(json)
    }

    val body = jsonArray.toString().toRequestBody("application/json".toMediaType())

    CoroutineScope(Dispatchers.IO).launch {
        try {
            client.newCall(Request.Builder().url(url).post(body).build()).execute().use { response ->
                println("Ruta enviada al servidor: ${response.code}")
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
