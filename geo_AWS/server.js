// ==========================
// IMPORTACIÓN DE MÓDULOS
// ==========================
const express = require("express");           // Framework web para crear el servidor HTTP
const bodyParser = require("body-parser");    // Middleware para procesar JSON en solicitudes
const http = require("http");                 // Servidor HTTP nativo de Node.js
const { Server } = require("socket.io");      // Comunicación en tiempo real con WebSockets
const axios = require("axios");               // Cliente HTTP para hacer peticiones externas (OpenStreetMap, OSRM)

// ==========================
// CONFIGURACIÓN DEL SERVIDOR
// ==========================
const app = express();                        // Inicializamos Express
const server = http.createServer(app);        // Creamos servidor HTTP usando Express
const io = new Server(server);                // Inicializamos Socket.IO para tiempo real

app.use(bodyParser.json());                   // Middleware para parsear JSON en las solicitudes

// ==========================
// VARIABLES GLOBALES
// ==========================
let pathPoints = [];          // Almacena todas las ubicaciones recibidas
let currentRoute = [];        // Almacena la ruta actual
let lastKnownLocation = null; // Última ubicación recibida (con sensores y pasos)

// ==========================
// RUTA POST /ubicacion
// Recibe la ubicación y datos del dispositivo, los guarda y los emite en tiempo real
// ==========================
app.post("/ubicacion", (req, res) => {
    // Extraemos datos enviados desde el dispositivo
    const { lat, lng, deviceId, accelerometer, stepCount, speed } = req.body;

    // Validamos que se hayan enviado latitud y longitud
    if (lat && lng) {
        const newPoint = { 
            lat, 
            lng, 
            fecha: new Date().toISOString(),   // Fecha y hora actual en formato ISO
            deviceId,
            accelerometer: accelerometer || [0, 0, 0], // Valor predeterminado si no viene
            stepCount: stepCount || 0,                  // Valor predeterminado si no viene
            speed: speed || 0                           // Valor predeterminado si no viene
        };

        pathPoints.push(newPoint);                    // Guardamos el nuevo punto
        lastKnownLocation = { lat, lng, accelerometer, stepCount, speed }; // Actualizamos última ubicación
        console.log("Nueva ubicación recibida:", newPoint);

        io.emit("newLocation", newPoint);            // Emitimos a todos los clientes conectados

        res.json({ mensaje: "Ubicación recibida correctamente" }); // Respondemos al dispositivo
    } else {
        res.status(400).json({ error: "Faltan parámetros lat y lng" });
    }
});

// ==========================
// RUTA POST /ruta
// Recibe una ruta completa desde un cliente y la emite a todos
// ==========================
app.post("/ruta", (req, res) => {
    // Guardamos solo latitud y longitud de cada punto
    currentRoute = req.body.map(point => ({ lat: point.lat, lng: point.lng }));

    io.emit("newRoute", currentRoute);            // Enviamos la ruta a todos los clientes
    res.json({ mensaje: "Ruta recibida correctamente" });
});

// ==========================
// RUTA GET /buscar
// Permite buscar lugares usando OpenStreetMap (Nominatim)
// ==========================
app.get("/buscar", async (req, res) => {
    const query = req.query.q;           // Término de búsqueda
    const { lat, lng } = req.query;      // Coordenadas opcionales para acotar la búsqueda

    if (!query) {                        // Validamos que haya un término
        return res.status(400).json({ error: "Falta el parámetro de búsqueda" });
    }

    try {
        // URL base de Nominatim
        let url = `https://nominatim.openstreetmap.org/search?q=${encodeURIComponent(query)}&format=json&limit=5`;

        // Si se envían coordenadas, definimos un viewbox para limitar resultados cercanos
        if (lat && lng) {
            const viewbox = `${parseFloat(lng) - 0.05},${parseFloat(lat) + 0.05},${parseFloat(lng) + 0.05},${parseFloat(lat) - 0.05}`;
            url += `&viewbox=${viewbox}&bounded=1`;
        }

        // Hacemos la petición HTTP a Nominatim
        const response = await axios.get(url, {
            headers: { "User-Agent": "GeoShareApp/1.0" } // Nominatim requiere User-Agent
        });

        res.json(response.data);           // Devolvemos resultados al cliente
    } catch (error) {
        console.error("Error en búsqueda:", error);
        res.status(500).json({ error: "Error al buscar lugar" });
    }
});

// ==========================
// RUTA GET /ruta
// Calcula ruta entre dos puntos usando OSRM
// ==========================
app.get("/ruta", async (req, res) => {
    const { startLat, startLng, endLat, endLng } = req.query;

    // Validamos que se hayan enviado todas las coordenadas
    if (!startLat || !startLng || !endLat || !endLng) {
        return res.status(400).json({ error: "Faltan parámetros de coordenadas" });
    }

    try {
        // Petición a OSRM (Open Source Routing Machine) para calcular ruta en coche
        const response = await axios.get(
            `http://router.project-osrm.org/route/v1/driving/${startLng},${startLat};${endLng},${endLat}?geometries=geojson`
        );

        // Transformamos la ruta a un arreglo de objetos con lat y lng
        const route = response.data.routes[0].geometry.coordinates.map(coord => ({
            lat: coord[1],
            lng: coord[0]
        }));

        currentRoute = route;               // Guardamos la ruta actual
        io.emit("newRoute", currentRoute);  // Emitimos la ruta a todos los clientes

        res.json({ mensaje: "Ruta calculada correctamente", route });
    } catch (error) {
        console.error("Error al calcular ruta:", error);
        res.status(500).json({ error: "Error al calcular ruta" });
    }
});

// ==========================
// RUTA GET /
// Página principal con mapa interactivo
// ==========================
app.get("/", (req, res) => {
    res.send(`
        <html>
            <head>
                <title>Recorrido en tiempo real</title>
                <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css" />
                <style>
                    #map { height: 600px; width: 100%; }      /* Contenedor del mapa */
                    #info { margin-bottom: 10px; }           /* Información del recorrido */
                    #searchContainer { position: relative; } /* Contenedor de búsqueda */
                    #searchInput { width: 200px; margin-right: 10px; }
                    #sugerencias { 
                        border: 1px solid #ccc; 
                        position: absolute; 
                        background: white; 
                        z-index: 1000; 
                        width: 200px; 
                        max-height: 200px; 
                        overflow-y: auto; 
                    }
                </style>
            </head>
            <body>
                <!-- Panel de información y búsqueda -->
                <div id="info">
                    <h2>Recorrido actual</h2>
                    <p>Puntos: <span id="pointsCount">0</span></p>
                    <p>Última ubicación: <span id="lastLocation"></span></p>
                    <p>Fecha: <span id="lastDate"></span></p>
                    <div id="searchContainer">
                        <input type="text" id="searchInput" placeholder="Buscar lugar o dirección" oninput="mostrarSugerencias()">
                        <div id="sugerencias"></div>
                        <button onclick="calcularRuta()" id="routeButton" disabled>Calcular Ruta</button>
                    </div>
                </div>

                <!-- Contenedor del mapa -->
                <div id="map"></div>

                <!-- Scripts para mapa y WebSocket -->
                <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
                <script src="/socket.io/socket.io.js"></script>

                <script>
                    // ==========================
                    // VARIABLES DEL MAPA
                    // ==========================
                    let map;                // Objeto del mapa
                    let markers = [];       // Lista de círculos de ubicación
                    let routeLayer = null;  // Polilínea de la ruta actual
                    let lastMarker = null;  // Marcador de última posición
                    let lastSearchResult = null; // Lugar buscado
                    let searchMarker = null;     // Marcador del lugar buscado
                    let sugerenciasData = [];    // Datos de sugerencias de búsqueda

                    // ==========================
                    // FUNCIONES DEL MAPA
                    // ==========================

                    // Inicializa el mapa con los puntos recibidos
                    function initMap(initialPoints = []) {
                        map = L.map('map').setView(
                            initialPoints.length ? [initialPoints[initialPoints.length - 1].lat, initialPoints[initialPoints.length - 1].lng] 
                                                  : [-13.5223828, -71.9529381], 15);

                        L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
                            attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
                        }).addTo(map);

                        // Dibujar todos los puntos iniciales
                        initialPoints.forEach((pos) => {
                            const circle = L.circle([pos.lat, pos.lng], {
                                color: 'blue',
                                fillColor: 'blue',
                                fillOpacity: 1,
                                radius: 2
                            }).addTo(map);
                            markers.push(circle);
                        });

                        // Marcador de última posición con popup
                        if (initialPoints.length) {
                            lastMarker = L.marker([initialPoints[initialPoints.length - 1].lat, initialPoints[initialPoints.length - 1].lng], {
                                title: "Última posición"
                            }).addTo(map)
                              .bindPopup(getPopupContent(initialPoints[initialPoints.length - 1]))
                              .openPopup();
                            updateInfo(initialPoints[initialPoints.length - 1]);
                        }
                    }

                    // Contenido del popup con detalles del punto
                    function getPopupContent(point) {
                        return \`
                            <b>Última posición</b><br>
                            Lat: \${point.lat.toFixed(6)}<br>
                            Lng: \${point.lng.toFixed(6)}<br>
                            Fecha: \${point.fecha}<br>
                            Acelerómetro: X=\${Number(point.accelerometer[0]).toFixed(2)}, Y=\${Number(point.accelerometer[1]).toFixed(2)}, Z=\${Number(point.accelerometer[2]).toFixed(2)} m/s²<br>
                            Pasos: \${point.stepCount}<br>
                            Velocidad: \${Number(point.speed).toFixed(2)} m/s
                        \`;
                    }

                    // Actualiza información en el panel
                    function updateInfo(point) {
                        document.getElementById("pointsCount").innerText = markers.length;
                        document.getElementById("lastLocation").innerText = "Lat " + point.lat.toFixed(6) + ", Lng " + point.lng.toFixed(6);
                        document.getElementById("lastDate").innerText = point.fecha;
                    }

                    // ==========================
                    // BÚSQUEDA DE LUGARES
                    // ==========================
                    function mostrarSugerencias() {
                        const query = document.getElementById("searchInput").value;
                        const sugerenciasDiv = document.getElementById("sugerencias");
                        sugerenciasDiv.innerHTML = "";
                        if (!query) return;

                        const lat = lastMarker ? lastMarker.getLatLng().lat : -13.5223828;
                        const lng = lastMarker ? lastMarker.getLatLng().lng : -71.9529381;

                        fetch(\`/buscar?q=\${encodeURIComponent(query)}&lat=\${lat}&lng=\${lng}\`)
                            .then(res => res.json())
                            .then(data => {
                                sugerenciasData = data;
                                data.forEach((item, index) => {
                                    const div = document.createElement("div");
                                    div.innerText = item.display_name;
                                    div.style.padding = "4px";
                                    div.style.cursor = "pointer";
                                    div.onmouseover = () => div.style.background = "#eee";
                                    div.onmouseout = () => div.style.background = "white";
                                    div.onclick = () => seleccionarSugerencia(index);
                                    sugerenciasDiv.appendChild(div);
                                });
                            })
                            .catch(error => console.error("Error en búsqueda:", error));
                    }

                    // Selecciona sugerencia y marca en el mapa
                    function seleccionarSugerencia(index) {
                        const item = sugerenciasData[index];
                        lastSearchResult = { lat: parseFloat(item.lat), lon: parseFloat(item.lon) };
                        if (searchMarker) map.removeLayer(searchMarker);

                        searchMarker = L.marker([lastSearchResult.lat, lastSearchResult.lon])
                            .addTo(map)
                            .bindPopup(item.display_name)
                            .openPopup();

                        map.setView([lastSearchResult.lat, lastSearchResult.lon], 15);
                        document.getElementById("routeButton").disabled = false;
                        document.getElementById("sugerencias").innerHTML = "";
                        document.getElementById("searchInput").value = item.display_name;
                    }

                    // ==========================
                    // CÁLCULO DE RUTA
                    // ==========================
                    function calcularRuta() {
                        if (!lastSearchResult || !lastMarker) {
                            alert("No hay ubicación actual o destino seleccionado");
                            return;
                        }
                        const start = lastMarker.getLatLng();
                        const end = lastSearchResult;

                        fetch(\`/ruta?startLat=\${start.lat}&startLng=\${start.lng}&endLat=\${end.lat}&endLng=\${end.lon}\`)
                            .then(response => response.json())
                            .then(data => {
                                if (data.route) {
                                    if (routeLayer) map.removeLayer(routeLayer);
                                    routeLayer = L.polyline(data.route.map(p => [p.lat, p.lng]), { color: 'red', weight: 4 }).addTo(map);
                                    map.fitBounds(routeLayer.getBounds());
                                }
                            })
                            .catch(error => { console.error("Error al calcular ruta:", error); alert("Error al calcular ruta"); });
                    }

                    // ==========================
                    // SOCKET.IO EN TIEMPO REAL
                    // ==========================
                    const socket = io();

                    socket.on("connect", () => { console.log("Conectado al servidor en tiempo real"); socket.emit("getInitialPoints"); });

                    socket.on("initialPoints", (initialPoints) => { initMap(initialPoints); });

                    socket.on("newLocation", (newPoint) => {
                        const circle = L.circle([newPoint.lat, newPoint.lng], { color: 'blue', fillColor: 'blue', fillOpacity: 1, radius: 2 }).addTo(map);
                        markers.push(circle);

                        if (!lastMarker) {
                            lastMarker = L.marker([newPoint.lat, newPoint.lng], { title: "Última posición" })
                                .addTo(map).bindPopup(getPopupContent(newPoint)).openPopup();
                        } else {
                            lastMarker.setLatLng([newPoint.lat, newPoint.lng]).bindPopup(getPopupContent(newPoint));
                        }

                        map.setView([newPoint.lat, newPoint.lng], 15);
                        updateInfo(newPoint);
                    });

                    socket.on("newRoute", (routePoints) => {
                        if (routeLayer) map.removeLayer(routeLayer);
                        routeLayer = L.polyline(routePoints.map(p => [p.lat, p.lng]), { color: 'red', weight: 4 }).addTo(map);
                        map.fitBounds(routeLayer.getBounds());
                    });

                    window.onload = () => { if (!map) initMap(); };
                </script>
            </body>
        </html>
    `);
});

// ==========================
// CONEXIÓN DE SOCKET.IO
// ==========================
io.on("connection", (socket) => {
    console.log("Nuevo cliente conectado");

    // Enviar datos iniciales al cliente recién conectado
    socket.emit("initialPoints", pathPoints);
    socket.emit("newRoute", currentRoute);

    socket.on("disconnect", () => {
        console.log("Cliente desconectado");
    });
});

// ==========================
// INICIO DEL SERVIDOR
// ==========================
server.listen(80, "0.0.0.0", () => {
    console.log("Servidor corriendo en http://0.0.0.0:80 con Socket.IO");
});
