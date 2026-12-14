# Mapero

[![CI](https://github.com/gml33/Mapero/actions/workflows/ci.yml/badge.svg)](https://github.com/gml33/Mapero/actions/workflows/ci.yml)

![Mapero: mapa urbano con señales WiFi y puntos GPS](docs/assets/mapero-cover.jpg)

Mapero es una app Android que registra las redes WiFi mientras caminás: guarda la señal de cada una junto con la posición GPS y las dibuja sobre un mapa de OpenStreetMap. Si querés compartir lo que mapeaste, la app sube las mediciones a un servidor propio que las muestra en una web en tiempo real.

Arriba de eso hay un juego: la ciudad se divide en hexágonos de unos 150 m y cada uno es de quien más lo recorrió en los últimos días.

## Qué hay adentro

- **App Android en Java.** Escanea desde un servicio en primer plano, así sigue con la pantalla apagada. El intervalo de escaneo se ajusta a la velocidad a la que te movés. Guarda todo en Room, con migraciones probadas.
- **Ubicación de cada red.** Una antena no dice dónde está. Mapero la estima por trilateración, con mínimos cuadrados (Gauss-Newton) sobre un modelo de propagación log-distance. Los dos parámetros del modelo se calibran desde la app.
- **Servidor en Node.js y PostgreSQL.** La ingesta es por lotes, y si un lote llega dos veces no se duplica nada. Las mediciones nuevas salen por WebSocket a la web. Tiene límite de peticiones y descarta los puntos que implicarían moverse a una velocidad imposible.
- **Web con Leaflet** y un panel de administración con roles.
- **El juego** usa celdas H3. Lo recorrido pierde peso con los días (unos 7), y una celda queda en disputa cuando el segundo jugador tiene al menos el 60 % del puntaje del dueño.
- **CI en GitHub Actions.** Revisa que no haya secretos subidos (Gitleaks), corre los tests del servidor y los tests JVM de Android, y compila el APK.

## Probarlo sin un Android

Con Docker alcanza para ver la web con datos. La carga de demo deja tres personas que recorrieron el centro de Posadas; las redes son inventadas.

```bash
cp .env.example .env
docker compose up -d --build
docker compose exec web npm run seed:demo
```

Abrí http://localhost:8080. Los usuarios son `demo-ana`, `demo-bruno` y `demo-caro`, y la contraseña de los tres es `demo-mapero`. Si volvés a correr la carga de demo, las fechas se renuevan y los territorios vuelven a estar vigentes.

Para entrar al panel en `/admin`, poné `ADMIN_USER=demo-ana` en el `.env` antes de levantar todo, corré la carga de demo y después `docker compose restart web`. El primer administrador se asigna al arrancar, y solo si ese usuario ya existe.

Para levantar el servidor sin Docker, con Node y un PostgreSQL propio, los pasos están en [`server/README.md`](server/README.md).

## La app Android

Hace falta JDK 17 y el SDK de Android 35. La app corre desde Android 8.0 (API 26).

```bash
cd android
./gradlew :app:assembleDebug      # APK de debug
./gradlew :app:installDebug       # compila e instala en el teléfono conectado
```

`android/local.properties` tiene que apuntar a tu SDK (`sdk.dir=/ruta/al/sdk`). No va al repo.

Con el teléfono conectado por USB, `./scripts/dev-online.sh` hace todo junto: levanta el servidor local, abre el túnel con `adb reverse`, instala la APK y abre la app apuntando a tu máquina. Acepta `SERVER_USER`, `SERVER_PASS` y `STREAMING=true` como variables.

### Cómo se usa

1. Aceptá los permisos: ubicación, dispositivos WiFi cercanos y notificaciones.
2. Tocá el botón para empezar a mapear y salí a caminar. Podés apagar la pantalla.
3. Para subir datos, conectate en el menú → Servidor (si el usuario no existe, se crea). El botón "Streaming" decide si se suben en vivo o quedan solo en el teléfono. Al conectarte se sube lo pendiente, y solo lo que el servidor todavía no tiene.
4. Desde el menú podés filtrar por tipo de red, banda y señal mínima, buscar una red por nombre, ocultar redes, calibrar y exportar a CSV o KML. La exportación respeta los filtros.

## Estructura

```
android/   app Android (Gradle, Java)
server/    API, web en tiempo real y panel de administración (Node.js)
docs/      arquitectura y cómo se agrupan y ubican las redes
scripts/   dev-online.sh
```

Más detalle en [`docs/arquitectura.md`](docs/arquitectura.md) y [`docs/agregacion.md`](docs/agregacion.md).

## Tests

```bash
cd server && npm ci && npm test                  # servidor
cd android && ./gradlew :app:testDebugUnitTest   # app, en la JVM con Robolectric
```

En el servidor hay tests del anti-cheat, de los filtros, de la caché, del límite de peticiones, de los territorios y de los datos de demo. En la app se prueban la agregación, la trilateración, la sincronización del DAO, las migraciones de Room y la exportación.

## Decisiones que vale la pena contar

- **Agrupar por nombre de red.** Una misma red suele tener varias antenas, cada una con su BSSID y el mismo SSID. Mapero las junta en un solo punto por SSID; las redes ocultas se agrupan por BSSID para no mezclarlas entre sí.
- **Señal suavizada.** Cada BSSID pasa por una media móvil exponencial (α = 0,5), y los saltos de más de 30 dBm se descartan como ruido.
- **Calibración por defecto pensada para la calle:** −45 dBm a 1 m y exponente de pérdida 2,0. Se cambia desde la app o, para todos, desde el panel.
- **Seguridad en tres estados.** Abierta, protegida o sin dato. Las mediciones viejas no traen ese dato, y contarlas como abiertas sería mentir; la app y el servidor clasifican con el mismo criterio.
- **Subida incremental.** La app recuerda el id de la última fila que el servidor confirmó. El servidor ignora lo repetido gracias a un índice único por usuario, red y momento.
- **Android limita los escaneos.** Sobre todo en segundo plano, el sistema puede espaciarlos más de lo que la app pide. A paso normal, unos 4 a 5 km/h, el equilibrio entre cobertura y muestras por red es bueno.

## Lo que falta

En el código no quedó nada a medio hacer. Lo pendiente es esto, más o menos en orden:

1. **Capturas de la app** en este README.
2. **Publicar en Play Store.** Falta configurar la firma de release, armar el AAB y completar la ficha: ícono adaptativo, imagen destacada, capturas y una página con la política de privacidad.
3. **Mostrar en la app cuándo fue la última sincronización.** La web ya muestra la fecha de la última actualización.
4. **API:** el detalle de una red y paginar la lista de redes.
5. **Panel:** desactivar usuarios en vez de borrarlos, un registro de auditoría y un botón para recalcular territorios.
6. **Juego:** una forma de reconquistar celdas y ver los frentes entre jugadores en las celdas vecinas.

Hay ideas más grandes sin fecha (login con Google, un plan Pro y un modo para mapear navegando, sin WiFi). Están con más detalle en [`ROADMAP.md`](ROADMAP.md).

## Si algo no anda

- **No aparecen redes nuevas:** revisá que el WiFi esté prendido y que diste los permisos de ubicación y de dispositivos cercanos. Sin señal de GPS no se guarda nada.
- **El mapa no carga:** las teselas de OpenStreetMap necesitan internet.
- **El servicio se corta en segundo plano:** Ajustes → Apps → Mapero → Batería → Sin restricciones.
- **Error de SSL en la app:** una build release necesita una URL `https://`. Las de debug aceptan `http://IP:8080`, solo para desarrollo.

## Privacidad

Las mediciones (BSSID, SSID, señal, frecuencia, capabilities y la posición GPS de cada escaneo) quedan en el teléfono. Si activás el streaming o te conectás a un servidor, esas mismas mediciones se guardan en ese servidor. El proyecto no manda nada a terceros por su cuenta.

Cualquiera que abra la web ve las redes agrupadas por nombre con su posición aproximada, los territorios y el ranking. Con sesión iniciada ve además las mediciones en vivo.

El servidor no cifra el tráfico por sí solo. Para exponerlo a internet, poné adelante un proxy con TLS, usá una URL `https://` en la app y configurá `CORS_ORIGIN` si la web vive en otro dominio. Como las mediciones incluyen posiciones GPS, compartilas solo con un servidor que controles y con el consentimiento de las personas afectadas.

Los reportes de seguridad van por [`SECURITY.md`](SECURITY.md), no como issues públicos. Para colaborar, [`CONTRIBUTING.md`](CONTRIBUTING.md).

## Licencia

El código se distribuye bajo la [Apache License 2.0](LICENSE). Los datos que recolecta la app no forman parte de la licencia.
