/**
 * Datos de demostración: tres personas que caminan por el centro de Posadas
 * con la app abierta.
 *
 * Sirve para que alguien que levanta el proyecto por primera vez vea el mapa
 * con redes, territorios y ranking sin tener que salir a caminar con un
 * Android. Las redes son inventadas: ni los nombres ni los BSSID existen.
 *
 * Todo sale de un generador con semilla fija, así que dos corridas dan las
 * mismas redes y los mismos recorridos. Lo único que cambia es la fecha, que
 * se toma de `now` para que los territorios no se venzan.
 */

export const DEMO_PASSWORD = 'demo-mapero';
export const DEMO_CENTER = { lat: -27.3670, lon: -55.8965 };

/** Usuarios y recorridos, en metros (este, norte) desde el centro. */
const WALKS = [
  {
    username: 'demo-ana',
    daysAgo: 0.2,
    route: [[-450, -150], [-450, 200], [-120, 200], [-120, -150], [-450, -150]],
  },
  {
    username: 'demo-bruno',
    daysAgo: 1.5,
    route: [[100, -250], [100, 250], [450, 250], [450, -250], [100, -250]],
  },
  {
    username: 'demo-caro',
    daysAgo: 3,
    route: [[-350, -300], [-350, -50], [350, -50], [350, 150], [-200, 150]],
  },
];

const NOMBRES = [
  'Casa Gomez', 'Kiosco Central', 'Biblioteca Libre', 'Panaderia La Espiga',
  'Consultorio 2B', 'Familia Benitez', 'Taller Mecanico Sur', 'Depto 4A',
  'Cafe del Puerto', 'Libreria Arandu', 'Estudio Juridico', 'Gimnasio Fuerza',
  'Hostel Rio', 'Ferreteria Norte', 'Invitados', 'Oficina 301',
  'Farmacia Costanera', 'Verduleria Don Luis', 'Escuela 12 Docentes',
  'Club Atletico', 'Peluqueria Mabel', 'Depto 2C', 'Familia Duarte',
  'Rotiseria El Mate', 'Inmobiliaria Centro', 'Casa Rios', 'Optica Vision',
  'Heladeria Polo', 'Estudio Contable', 'Casa Fernandez',
];
const OCULTAS = 4;
/** Mismo nombre en varias antenas: muestra la agrupación por SSID. */
const RED_COMPARTIDA = 'Plaza-WiFi-Libre';

const PASO_M = 15;           // distancia entre escaneos
const PASO_S = 12;           // ~4,5 km/h, una caminata normal
const ALCANCE_M = 150;       // más lejos el teléfono ya no ve la red
const PISO_DBM = -92;        // señal mínima que reporta Android
const P0 = -45;              // señal a 1 m
const N = 2.2;               // exponente de pérdida en la calle

/** Generador pseudoaleatorio con semilla (mulberry32). */
function generador(semilla) {
  let a = semilla >>> 0;
  return () => {
    a = (a + 0x6D2B79F5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** Pasa metros (este, norte) a coordenadas, cerca del centro. */
function aCoordenadas(este, norte, centro) {
  const lat = centro.lat + norte / 111320;
  const lon = centro.lon + este / (111320 * Math.cos(centro.lat * Math.PI / 180));
  return { lat, lon };
}

function bssid(azar) {
  const bytes = [0x02]; // bit de dirección local: no choca con un fabricante real
  for (let i = 0; i < 5; i++) bytes.push(Math.floor(azar() * 256));
  return bytes.map(b => b.toString(16).padStart(2, '0')).join(':');
}

function frecuencia(azar) {
  const r = azar();
  if (r < 0.7) return 2412 + 5 * Math.floor(azar() * 11);   // 2,4 GHz, canales 1-11
  if (r < 0.95) return [5180, 5240, 5745, 5805][Math.floor(azar() * 4)];
  return 5955 + 20 * Math.floor(azar() * 4);                 // 6 GHz
}

/** Antenas fijas repartidas por el centro, siempre las mismas. */
export function demoAccessPoints(centro = DEMO_CENTER) {
  const azar = generador(1804);
  const aps = [];
  // Tres antenas con el mismo nombre, unas pocas ocultas y el resto con
  // nombre propio, cada una distinta.
  const ssids = [
    RED_COMPARTIDA, RED_COMPARTIDA, RED_COMPARTIDA,
    ...Array(OCULTAS).fill(''),
    ...NOMBRES,
  ];
  for (const ssid of ssids) {
    // Las de la plaza quedan juntas, el resto repartidas por el centro.
    const enPlaza = ssid === RED_COMPARTIDA;
    const este = (azar() - 0.5) * (enPlaza ? 120 : 950);
    const norte = (azar() - 0.5) * (enPlaza ? 120 : 600);
    const abierta = ssid === RED_COMPARTIDA || azar() < 0.15;
    aps.push({
      bssid: bssid(azar),
      ssid,
      este,
      norte,
      ...aCoordenadas(este, norte, centro),
      frequency: frecuencia(azar),
      capabilities: abierta ? '[ESS]' : '[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]',
    });
  }
  return aps;
}

/** Puntos cada PASO_M metros a lo largo del recorrido. */
function puntosDelRecorrido(route) {
  const puntos = [];
  for (let i = 0; i < route.length - 1; i++) {
    const [x0, y0] = route[i];
    const [x1, y1] = route[i + 1];
    const largo = Math.hypot(x1 - x0, y1 - y0);
    const pasos = Math.max(1, Math.round(largo / PASO_M));
    for (let p = 0; p < pasos; p++) {
      const f = p / pasos;
      puntos.push([x0 + (x1 - x0) * f, y0 + (y1 - y0) * f]);
    }
  }
  puntos.push(route[route.length - 1]);
  return puntos;
}

/**
 * Mediciones de cada usuario de demo, en el formato que manda la app.
 * Devuelve [{ username, measurements: [...] }].
 */
export function buildDemoWalks({ now = Date.now(), centro = DEMO_CENTER } = {}) {
  const aps = demoAccessPoints(centro);
  const azar = generador(33);

  return WALKS.map(({ username, daysAgo, route }) => {
    const inicio = Math.round(now - daysAgo * 86400000);
    const measurements = [];
    puntosDelRecorrido(route).forEach(([x, y], i) => {
      const ts = inicio + i * PASO_S * 1000;
      const { lat, lon } = aCoordenadas(x, y, centro);
      for (const ap of aps) {
        const d = Math.hypot(ap.este - x, ap.norte - y);
        if (d > ALCANCE_M) continue;
        const ruido = (azar() - 0.5) * 8;
        const rssi = Math.round(P0 - 10 * N * Math.log10(Math.max(d, 1)) + ruido);
        if (rssi < PISO_DBM) continue;
        measurements.push({
          bssid: ap.bssid,
          ssid: ap.ssid,
          latitude: lat,
          longitude: lon,
          rssi,
          frequency: ap.frequency,
          capabilities: ap.capabilities,
          timestamp: ts,
        });
      }
    });
    return { username, measurements };
  });
}
