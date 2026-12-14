import { test } from 'node:test';
import assert from 'node:assert/strict';

import { buildDemoWalks, demoAccessPoints } from '../src/demo.js';
import { AntiCheat } from '../src/anti-cheat.js';
import { buildTerritories, territoryOptions } from '../src/territories.js';

const AHORA = Date.UTC(2026, 11, 14, 18, 0, 0);

test('demo: dos corridas con la misma fecha dan lo mismo', () => {
  assert.deepEqual(buildDemoWalks({ now: AHORA }), buildDemoWalks({ now: AHORA }));
});

test('demo: tres usuarios, todos con mediciones', () => {
  const walks = buildDemoWalks({ now: AHORA });
  assert.deepEqual(walks.map(w => w.username), ['demo-ana', 'demo-bruno', 'demo-caro']);
  for (const w of walks) assert.ok(w.measurements.length > 100, `${w.username} casi sin datos`);
});

test('demo: el anti-cheat acepta todos los recorridos', () => {
  const ac = new AntiCheat();
  buildDemoWalks({ now: AHORA }).forEach((w, userId) => {
    for (const m of w.measurements) {
      assert.ok(ac.accepts(userId, m.latitude, m.longitude, m.timestamp),
        `${w.username} rechazado en ${m.timestamp}`);
    }
  });
});

test('demo: señales dentro de lo que reporta Android', () => {
  for (const w of buildDemoWalks({ now: AHORA })) {
    for (const m of w.measurements) {
      assert.ok(m.rssi <= -30 && m.rssi >= -92, `rssi fuera de rango: ${m.rssi}`);
    }
  }
});

test('demo: todo cae en los últimos 30 días, que es lo que mira el juego', () => {
  const limite = AHORA - 30 * 86400000;
  for (const w of buildDemoWalks({ now: AHORA })) {
    for (const m of w.measurements) {
      assert.ok(m.timestamp > limite && m.timestamp <= AHORA + 86400000);
    }
  }
});

test('demo: BSSID únicos y con formato MAC', () => {
  const aps = demoAccessPoints();
  const unicos = new Set(aps.map(a => a.bssid));
  assert.equal(unicos.size, aps.length);
  for (const b of unicos) assert.match(b, /^([0-9a-f]{2}:){5}[0-9a-f]{2}$/);
});

test('demo: hay una red con varias antenas y alguna red oculta', () => {
  const porNombre = new Map();
  for (const ap of demoAccessPoints()) {
    porNombre.set(ap.ssid, (porNombre.get(ap.ssid) || 0) + 1);
  }
  assert.ok([...porNombre.entries()].some(([n, c]) => n !== '' && c > 1));
  assert.ok(porNombre.has(''));
});

test('demo: los tres usuarios se quedan con territorio', () => {
  const filas = buildDemoWalks({ now: AHORA }).flatMap((w, i) =>
    w.measurements.map(m => ({
      user_id: i + 1, name: w.username,
      latitude: m.latitude, longitude: m.longitude, ts: new Date(m.timestamp),
    })));
  const territorios = buildTerritories(filas, territoryOptions({}), AHORA);
  const duenos = new Set(territorios.map(t => t.owner));
  assert.ok(territorios.length > 10, `pocos territorios: ${territorios.length}`);
  assert.ok(duenos.size >= 3, `dueños: ${[...duenos].join(', ')}`);
});
