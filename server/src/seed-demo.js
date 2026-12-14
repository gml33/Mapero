/**
 * Carga los datos de demostración en la base configurada en DATABASE_URL.
 *
 *   npm run seed:demo
 *   docker compose exec web npm run seed:demo
 *
 * Crea los usuarios de demo si no existen y les reemplaza las mediciones, así
 * que se puede correr de nuevo cuando los territorios se vencen. No toca los
 * datos de ningún otro usuario.
 */
import { pool, initDb } from './db.js';
import { createUser } from './auth.js';
import { buildDemoWalks, DEMO_PASSWORD } from './demo.js';

async function idDeUsuario(username) {
  const { rows } = await pool.query('SELECT id FROM users WHERE username = $1', [username]);
  if (rows.length > 0) return rows[0].id;
  const user = await createUser(username, DEMO_PASSWORD);
  return user.id;
}

async function main() {
  await initDb();
  for (const { username, measurements } of buildDemoWalks()) {
    const userId = await idDeUsuario(username);
    const client = await pool.connect();
    try {
      await client.query('BEGIN');
      await client.query('DELETE FROM measurements WHERE user_id = $1', [userId]);
      for (let i = 0; i < measurements.length; i += 500) {
        const params = [];
        const tuples = measurements.slice(i, i + 500).map((m) => {
          const fila = [userId, m.bssid, m.ssid, m.latitude, m.longitude, m.rssi,
            m.frequency, m.capabilities, new Date(m.timestamp)];
          const start = params.length;
          params.push(...fila);
          return `(${fila.map((_, c) => '$' + (start + c + 1)).join(',')})`;
        });
        await client.query(
          `INSERT INTO measurements
             (user_id, bssid, ssid, latitude, longitude, rssi, frequency, capabilities, ts)
           VALUES ${tuples.join(',')}
           ON CONFLICT (user_id, bssid, ts) DO NOTHING`, params);
      }
      await client.query('COMMIT');
    } catch (e) {
      await client.query('ROLLBACK');
      throw e;
    } finally {
      client.release();
    }
    console.log(`[demo] ${username}: ${measurements.length} mediciones`);
  }
  console.log(`[demo] listo. Contraseña de los usuarios de demo: ${DEMO_PASSWORD}`);
}

main()
  .catch((e) => {
    console.error('[demo] no se pudo cargar:', e.message);
    process.exitCode = 1;
  })
  .finally(() => pool.end());
