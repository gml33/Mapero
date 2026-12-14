# Roadmap

Qué está hecho, qué sigue y algunas ideas más grandes que todavía no tienen fecha.

## Hecho

- **App Android:** escaneo WiFi con GPS desde un servicio en primer plano, intervalo adaptado a la velocidad, mapa OSMDroid, filtros (tipo, banda, señal, redes ocultas), búsqueda por nombre, calibración y exportación a CSV y KML con los filtros aplicados.
- **Sincronización:** subida incremental por id con páginas de 200, sin duplicados aunque un lote llegue dos veces. Token y contraseña guardados cifrados en el teléfono.
- **Servidor:** ingesta por lotes, WebSocket para la web, redes agregadas por SSID, territorios H3 con decaimiento y disputa, ranking, configuración remota que la app descarga.
- **Seguridad:** sesiones que vencen a los 30 días y logout, contraseña de al menos 8 caracteres, límite de peticiones en login, registro e ingesta, anti-cheat de velocidad, CORS limitado al mismo origen por defecto.
- **Panel de administración:** estadísticas, usuarios y roles, mediciones con filtros, configuración del sistema.
- **Infraestructura:** Docker Compose con PostgreSQL, datos de demo, CI con Gitleaks, tests del servidor, tests JVM de Android y build del APK. `minSdk 26`, `targetSdk 35`.

## Lo que sigue

1. **Publicar en Play Store.** Generar el keystore, configurar la firma de release con variables de entorno, armar el AAB (`./gradlew :app:bundleRelease`), subirlo a Internal Testing y completar la ficha: ícono adaptativo, imagen destacada de 1024×500, capturas y una URL con la política de privacidad.
2. **Mostrar en la app la última sincronización.** La web ya muestra la fecha de la última actualización.
3. **API:** detalle de una red (`GET /networks/{id}`) y paginación de `/api/networks`.
4. **Panel:** desactivar usuarios en vez de solo borrarlos, registro de auditoría y un botón para recalcular territorios.
5. **Juego:** mecánica de reconquista y ver los frentes entre jugadores en las celdas vecinas.

## Ideas sin fecha

- **Login con Google.** OAuth en la web y Google Sign-In en Android, asociando la cuenta de Google a un usuario interno sin perder el login actual.
- **Plan Pro.** Historial sin límite, exportación a GeoJSON, equipos, más frecuencia de escaneo. Necesitaría Google Play Billing y definir bien qué queda gratis.
- **Modo navegación.** La misma conquista por hexágonos, pero en el agua: solo GPS y rumbo, sin WiFi, y celdas que tienen que caer sobre agua.
