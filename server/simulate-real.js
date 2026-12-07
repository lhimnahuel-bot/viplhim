#!/usr/bin/env node
'use strict';

// Integration lab: starts the production relay locally and uses real TCP/WebSocket
// clients plus the VIPLHIM v1 packet format. All keys are ephemeral and loopback-only.
const crypto = require('node:crypto');
const net = require('node:net');
const path = require('node:path');
const { spawn } = require('node:child_process');
const fs = require('node:fs');

const ROOT = path.resolve(__dirname, '..');
const REPORT = path.join(ROOT, 'web', 'simulator', 'index.html');
const CELLS = ['Operaciones', 'Cocina y salón', 'Depósito', 'Administración'];
const USERS_PER_CELL = 10;
const WS_TIMEOUT = 5000;
const results = [];
const clients = [];
let relay;
let relayOutput = '';
let forwardedPackets = 0;

function check(condition, message, detail = '') {
  results.push({ name: message, ok: Boolean(condition), detail });
  if (!condition) throw new Error(`${message}${detail ? `: ${detail}` : ''}`);
}

function hmac(key, data) {
  return crypto.createHmac('sha256', key).update(data).digest();
}

function derive(ikm, info) {
  const prk = hmac(Buffer.alloc(32), ikm);
  return hmac(prk, Buffer.concat([Buffer.from(info, 'utf8'), Buffer.from([1])]));
}

function config(master) {
  const key = derive(master, 'viplhim-srv-1');
  const room = derive(master, 'viplhim-room-1').toString('hex').slice(0, 16);
  return { room, serverKey: key, netKey: derive(master, 'viplhim-net'), aesKey: derive(master, 'viplhim-aud-1') };
}

function authLine(context, wrong = false) {
  const ts = Math.floor(Date.now() / 1000);
  const key = wrong ? crypto.randomBytes(32) : context.serverKey;
  const mac = hmac(key, Buffer.from(`${context.room}|${ts}`, 'utf8')).toString('hex');
  return `AUTH ${context.room} ${ts} ${mac}`;
}

function packetHeader(type, channel, origin, seq, epoch) {
  const header = Buffer.alloc(13);
  header.writeUInt8(1, 0);
  header.writeUInt8(type, 1);
  header.writeUInt8(channel, 2);
  header.writeInt32BE(origin, 3);
  header.writeInt32BE(seq, 7);
  header.writeUInt16BE(epoch, 11);
  return header;
}

function nonce(origin, seq, epoch) {
  const out = Buffer.alloc(12);
  out.writeInt32BE(origin, 0);
  out.writeInt32BE(seq, 4);
  out.writeUInt16BE(epoch, 8);
  return out;
}

function makePacket(client, text, type = 5) {
  const seq = ++client.seq;
  const aad = packetHeader(type, 1, client.id, seq, client.epoch);
  const cipher = crypto.createCipheriv('aes-256-gcm', client.context.aesKey, nonce(client.id, seq, client.epoch));
  cipher.setAAD(aad);
  const ciphertext = Buffer.concat([cipher.update(Buffer.from(text, 'utf8')), cipher.final(), cipher.getAuthTag()]);
  const length = Buffer.alloc(2);
  length.writeUInt16BE(ciphertext.length);
  const mac = hmac(client.context.netKey, Buffer.concat([aad, length, ciphertext])).subarray(0, 8);
  const header = Buffer.alloc(16);
  header.writeUInt8(1, 0);
  header.writeUInt8(type, 1);
  header.writeUInt8(1, 2);
  header.writeUInt8(8, 3); // TTL used by MeshRouter.DEFAULT_TTL
  header.writeInt32BE(client.id, 4);
  header.writeInt32BE(seq, 8);
  header.writeUInt16BE(client.epoch, 12);
  header.writeUInt16BE(ciphertext.length, 14);
  return Buffer.concat([header, ciphertext, mac]);
}

class ReplayWindow {
  constructor() { this.states = new Map(); this.latest = new Map(); }
  accept(origin, epoch, seq, commit) {
    const last = this.latest.get(origin);
    if (last !== undefined && (((epoch - last) << 16) >> 16) < 0) return false;
    const key = `${origin}:${epoch}`;
    const state = this.states.get(key);
    if (!state) {
      if (commit) {
        this.states.set(key, { max: seq, bits: 1n });
        this.latest.set(origin, epoch);
      }
      return true;
    }
    const d = seq - state.max;
    if (d > 0) {
      if (commit) {
        state.bits = d >= 64 ? 1n : ((state.bits << BigInt(d)) | 1n) & ((1n << 64n) - 1n);
        state.max = seq;
      }
      return true;
    }
    const back = -d;
    if (back >= 64) return false;
    const mask = 1n << BigInt(back);
    if ((state.bits & mask) !== 0n) return false;
    if (commit) state.bits |= mask;
    return true;
  }
}

class Client {
  constructor(context, cell, name, platform) {
    this.context = context;
    this.cell = cell;
    this.name = name;
    this.platform = platform;
    this.id = crypto.randomInt(1, 0x7fffffff);
    this.epoch = crypto.randomInt(1, 65536);
    this.seq = 0;
    this.window = new ReplayWindow();
    this.messages = new Map();
    this.rejected = { mac: 0, replay: 0, decrypt: 0, malformed: 0 };
    this.waiters = new Map();
    this.forwarded = new Set();
    this.socket = null;
  }

  async connect(url, wrongKey = false) {
    const ws = new WebSocket(url);
    this.socket = ws;
    ws.binaryType = 'arraybuffer';
    let settled = false;
    return new Promise((resolve, reject) => {
      const timeout = setTimeout(() => {
        if (!settled) { settled = true; ws.close(); reject(new Error('WebSocket timeout')); }
      }, WS_TIMEOUT);
      ws.addEventListener('open', () => ws.send(authLine(this.context, wrongKey)));
      ws.addEventListener('message', event => {
        if (typeof event.data === 'string') {
          if (event.data === 'OK' && !settled) { settled = true; clearTimeout(timeout); resolve(true); }
          return;
        }
        this.receive(Buffer.from(event.data));
      });
      ws.addEventListener('close', () => {
        if (!settled) { settled = true; clearTimeout(timeout); resolve(false); }
      });
      ws.addEventListener('error', () => {
        if (!settled) { settled = true; clearTimeout(timeout); resolve(false); }
      });
      if (!wrongKey) clients.push(this);
    });
  }

  send(bytes) {
    if (!this.socket || this.socket.readyState !== WebSocket.OPEN) throw new Error('Client not connected');
    if (bytes.length >= 16 && bytes.readInt32BE(4) === this.id) {
      this.window.accept(this.id, bytes.readUInt16BE(12), bytes.readInt32BE(8), true);
    }
    this.socket.send(bytes);
  }

  receive(packet) {
    if (packet.length < 24) { this.rejected.malformed++; return; }
    const version = packet.readUInt8(0), type = packet.readUInt8(1), channel = packet.readUInt8(2);
    const origin = packet.readInt32BE(4), seq = packet.readInt32BE(8), epoch = packet.readUInt16BE(12);
    const length = packet.readUInt16BE(14);
    if (version !== 1 || packet.length !== 16 + length + 8 || channel !== 1) { this.rejected.malformed++; return; }
    const cipher = packet.subarray(16, 16 + length);
    const aad = packetHeader(type, channel, origin, seq, epoch);
    const len = Buffer.alloc(2); len.writeUInt16BE(length);
    const expected = hmac(this.context.netKey, Buffer.concat([aad, len, cipher])).subarray(0, 8);
    const got = packet.subarray(16 + length);
    if (!crypto.timingSafeEqual(expected, got)) { this.rejected.mac++; return; }
    if (!this.window.accept(origin, epoch, seq, false)) { this.rejected.replay++; return; }
    if (cipher.length < 16) { this.rejected.decrypt++; return; }
    let plain;
    try {
      const decipher = crypto.createDecipheriv('aes-256-gcm', this.context.aesKey, nonce(origin, seq, epoch));
      decipher.setAAD(aad);
      decipher.setAuthTag(cipher.subarray(cipher.length - 16));
      plain = Buffer.concat([decipher.update(cipher.subarray(0, -16)), decipher.final()]);
    } catch { this.rejected.decrypt++; return; }
    if (!this.window.accept(origin, epoch, seq, true)) { this.rejected.replay++; return; }
    const relayKey = `${origin}:${epoch}:${seq}`;
    const ttl = packet.readUInt8(3);
    if (this.platform === 'Android' && ttl > 1 && !this.forwarded.has(relayKey)) {
      this.forwarded.add(relayKey);
      const forwarded = Buffer.from(packet);
      forwarded.writeUInt8(ttl - 1, 3);
      this.send(forwarded);
      forwardedPackets++;
    }
    if (type !== 5) { this.rejected.malformed++; return; }
    const text = plain.toString('utf8');
    this.messages.set(text, (this.messages.get(text) || 0) + 1);
    for (const notify of this.waiters.get(text) || []) notify();
  }

  async waitFor(text, count = 1, timeout = 3000) {
    if ((this.messages.get(text) || 0) >= count) return true;
    return new Promise(resolve => {
      const timer = setTimeout(() => { cleanup(); resolve(false); }, timeout);
      const check = () => { if ((this.messages.get(text) || 0) >= count) { cleanup(); resolve(true); } };
      const cleanup = () => {
        clearTimeout(timer);
        const list = this.waiters.get(text) || [];
        this.waiters.set(text, list.filter(fn => fn !== check));
      };
      if (!this.waiters.has(text)) this.waiters.set(text, []);
      this.waiters.get(text).push(check);
    });
  }

  close() { try { this.socket?.close(); } catch {} }
}

async function freePort() {
  const probe = net.createServer();
  await new Promise((resolve, reject) => probe.once('error', reject).listen(0, '127.0.0.1', resolve));
  const { port } = probe.address();
  await new Promise(resolve => probe.close(resolve));
  return port;
}

async function waitRelay(url, child) {
  for (let i = 0; i < 60; i++) {
    if (child.exitCode !== null) throw new Error(`Relay exited early (${child.exitCode})`);
    try { if ((await fetch(`${url}/health`)).ok) return; } catch {}
    await new Promise(resolve => setTimeout(resolve, 100));
  }
  throw new Error(`Local relay did not become ready${relayOutput ? `: ${relayOutput.trim()}` : ''}`);
}

function renderReport(summary) {
  const stamp = new Date(summary.completedAt).toLocaleString('es-AR', { dateStyle: 'medium', timeStyle: 'medium' });
  const rows = summary.checks.map(item => `<article class="check ${item.ok ? 'ok' : 'bad'}"><span class="icon">${item.ok ? '✓' : '×'}</span><div><b>${escapeHtml(item.name)}</b><small>${escapeHtml(item.detail)}</small></div><strong>${item.ok ? 'APROBADO' : 'FALLÓ'}</strong></article>`).join('');
  const platforms = summary.platforms.map(item => `<div class="platform"><span>${escapeHtml(item.cell)}</span><b>${item.android} Android · ${item.windows} Windows virtuales</b></div>`).join('');
  return `<!doctype html>
<html lang="es-AR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="theme-color" content="#081521"><title>VIPLHIM · Verificación de integración</title>
<style>
:root{color-scheme:dark;--bg:#081521;--panel:#102335;--line:#29465a;--text:#f3f7fa;--muted:#9fb5c4;--cyan:#63d3e0;--green:#41d6a0;--red:#ff7784;--amber:#ffc66b}*{box-sizing:border-box}body{margin:0;background:radial-gradient(ellipse at 80% 0,#16415b,transparent 40%),var(--bg);color:var(--text);font:15px/1.5 system-ui,"Segoe UI",sans-serif}.wrap{width:min(980px,100% - 32px);margin:auto;padding:27px 0 48px}.brand{color:var(--cyan);letter-spacing:.12em;font-size:12px;font-weight:850}.hero{margin:30px 0 22px}.hero h1{font-size:clamp(28px,5vw,46px);letter-spacing:-.045em;line-height:1.05;margin:8px 0}.hero p,.muted{color:var(--muted)}.summary{display:grid;grid-template-columns:repeat(4,1fr);gap:10px}.stat,.panel{border:1px solid var(--line);border-radius:14px;background:linear-gradient(150deg,#142b3d,#0d1c29);padding:15px}.stat small{display:block;color:var(--muted)}.stat b{font-size:23px}.panel{margin-top:16px}.panel h2{font-size:16px;margin:0 0 12px}.checks{display:grid;gap:8px}.check{display:grid;grid-template-columns:28px 1fr auto;align-items:center;gap:10px;padding:11px;border-radius:10px;background:#0b1a26;border:1px solid #213b4e}.icon{width:25px;height:25px;border-radius:50%;display:grid;place-items:center;font-weight:900}.check.ok .icon{background:#12392f;color:var(--green)}.check.bad .icon{background:#482530;color:var(--red)}.check small{display:block;color:var(--muted);margin-top:2px}.check strong{font-size:10px;letter-spacing:.08em;color:var(--green)}.check.bad strong{color:var(--red)}.platforms{display:grid;grid-template-columns:repeat(2,1fr);gap:8px}.platform{display:flex;justify-content:space-between;gap:8px;padding:10px;border:1px solid #213b4e;border-radius:9px;color:var(--muted)}.platform b{color:var(--text);font-size:12px}.limits{border-left:3px solid var(--amber);padding:12px 14px;background:#201e18;color:#d1c4a5;border-radius:0 9px 9px 0}.limits b{color:var(--amber)}code{background:#0a1925;border:1px solid #29465a;padding:2px 5px;border-radius:5px;color:#b4e8ee}.source{color:var(--muted);font-size:12px}.pass{color:var(--green)}.fail{color:var(--red)}@media(max-width:650px){.summary{grid-template-columns:repeat(2,1fr)}.platforms{grid-template-columns:1fr}.check{grid-template-columns:25px 1fr}.check strong{grid-column:2}}
</style></head><body><main class="wrap"><div class="brand">VIPLHIM · LABORATORIO LOCAL DE INTEGRACIÓN</div>
<section class="hero"><h1>${summary.passed ? 'Protocolo de mensajería verificado' : 'La verificación encontró fallas'}</h1><p>Resultado de una corrida real contra el servidor de relé del proyecto, escuchando solo en este equipo. Ejecutado: ${escapeHtml(stamp)}.</p></section>
<section class="summary"><article class="stat"><small>ESTADO</small><b class="${summary.passed ? 'pass' : 'fail'}">${summary.passed ? 'APROBADO' : 'FALLÓ'}</b></article><article class="stat"><small>CLIENTES CONECTADOS</small><b>${summary.connected}/${summary.totalClients}</b></article><article class="stat"><small>MENSAJES ENTREGADOS</small><b>${summary.deliveries}</b></article><article class="stat"><small>REENVÍOS</small><b>${summary.forwardedPackets || 0}</b></article></section>
<section class="panel"><h2>Comprobaciones ejecutadas</h2><div class="checks">${rows}</div></section>
<section class="panel"><h2>Cuatro células y 40 clientes de protocolo</h2><div class="platforms">${platforms}</div><p class="source">Las etiquetas Windows/Android agrupan clientes virtuales para la carga. Todos ejecutan el mismo cliente de verificación; esto no equivale a abrir la app real en esos dispositivos.</p></section>
<section class="panel"><h2>Alcance de esta verificación</h2><div class="limits"><b>Validado con sockets reales:</b> handshake WebSocket, autenticación HMAC, paquetes binarios, AES‑GCM, MAC, broadcast simultáneo a 4 salas, aislamiento entre salas, rechazo de paquete alterado, repetición, TTL decrementado y límite de 64 conexiones. El servidor del proyecto se ejecutó en <code>127.0.0.1</code> con claves temporales y se cerró al finalizar.<br><br><b>Modelo local de repetición:</b> clientes Android virtuales reenvían paquetes cifrados una vez con TTL decrementado; la ventana por origen/época/secuencia evita duplicar la entrega. No se usó Bluetooth.<br><br><b>Límite físico:</b> los sockets son conexiones loopback; no son radios Wi‑Fi Direct/Nearby reales y no miden cobertura, batería ni rendimiento RF. La app ahora incluye Wi‑Fi Aware como transporte local preferido cuando el equipo lo admite; Nearby queda como compatibilidad y Bluetooth LE se apaga por defecto. La radio real y la interoperabilidad entre marcas requieren teléfonos compatibles.<br><br><b>Repetir:</b> desde la raíz del proyecto ejecutá <code>node server/simulate-real.js</code>. No instala paquetes; renueva claves y genera este informe.</div></section></main></body></html>`;
}

function escapeHtml(value) {
  return String(value).replace(/[&<>"']/g, char => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[char]);
}

async function main() {
  if (typeof WebSocket !== 'function') throw new Error('Se necesita Node.js 22 o posterior, con WebSocket integrado.');
  const start = Date.now();
  const configs = CELLS.map(() => config(crypto.randomBytes(32)));
  const rooms = Object.fromEntries(configs.map(item => [item.room, item.serverKey.toString('hex')]));
  const port = await freePort();
  const base = `http://127.0.0.1:${port}`;
  relay = spawn(process.execPath, [path.join(__dirname, 'server.js')], {
    cwd: ROOT,
    env: { ...process.env, ROOMS: JSON.stringify(rooms), PORT: String(port), HOST: '127.0.0.1', WEB_DIR: path.join(ROOT, 'web') },
    stdio: ['ignore', 'pipe', 'pipe'],
    windowsHide: true
  });
  relay.stdout.on('data', chunk => { relayOutput += chunk.toString(); });
  relay.stderr.on('data', chunk => { relayOutput += chunk.toString(); });
  await waitRelay(base, relay);

  const cellClients = [];
  for (let cell = 0; cell < CELLS.length; cell++) {
    const members = [];
    for (let i = 0; i < USERS_PER_CELL; i++) {
      const kind = i < 7 ? 'Android' : 'Windows';
      const client = new Client(configs[cell], cell, `${kind}-${i + 1}`, kind);
      const ok = await client.connect(`ws://127.0.0.1:${port}`);
      if (!ok) throw new Error(`No autenticó ${CELLS[cell]} ${client.name}`);
      members.push(client);
    }
    cellClients.push(members);
  }
  check(cellClients.flat().length === 40, '40 clientes conectan y autentican', '4 salas separadas · 10 clientes en cada sala');

  let totalDeliveries = 0;
  const concurrentRuns = cellClients.map(async (members, c) => {
    const [sender, ...receivers] = members;
    const token = `VIPLHIM-PRUEBA-${c}-${crypto.randomBytes(5).toString('hex')}`;
    sender.send(makePacket(sender, token));
    const received = await Promise.all(receivers.map(client => client.waitFor(token)));
    const foreign = cellClients.flatMap((other, index) => index === c ? [] : other).some(client => client.messages.has(token));
    const count = received.filter(Boolean).length;
    totalDeliveries += count;
    return { cell: c, count, foreign, token };
  });
  const concurrent = await Promise.all(concurrentRuns);
  await new Promise(resolve => setTimeout(resolve, 220));
  for (const result of concurrent) {
    const members = cellClients[result.cell];
    const [, ...receivers] = members;
    const exactlyOnce = receivers.every(client => client.messages.get(result.token) === 1);
    check(result.count === 9 && !result.foreign && exactlyOnce, `${CELLS[result.cell]}: entrega simultánea, cifrada y aislada`, `${result.count}/9 miembros; ${result.foreign ? 'filtración entre salas' : 'sin cruce entre salas'}; duplicados en app descartados`);
  }
  const duplicateDrops = cellClients.flat().reduce((sum, client) => sum + client.rejected.replay, 0);
  check(forwardedPackets > 0 && duplicateDrops > 0, 'Los repetidores Android reenvían sin duplicar la entrega', `${forwardedPackets} reenvíos TTL−1; ${duplicateDrops} paquetes repetidos filtrados por la ventana anti‑repetición; sin Bluetooth en la ruta local del modelo`);
  const meshForwardedPackets = forwardedPackets;

  const [sender, ...receivers] = cellClients[0];
  const tampered = makePacket(sender, `VIPLHIM-TAMPER-${crypto.randomBytes(4).toString('hex')}`);
  tampered[tampered.length - 1] ^= 0x80;
  const macBefore = receivers.map(client => client.rejected.mac);
  sender.send(tampered);
  await new Promise(resolve => setTimeout(resolve, 180));
  const macRejected = receivers.filter((client, index) => client.rejected.mac === macBefore[index] + 1).length;
  check(macRejected === 9, 'Paquete manipulado rechazado por los receptores', `${macRejected}/9 MAC inválidos descartados; el relé reenvía bytes sin descifrarlos`);

  const replayToken = `VIPLHIM-REPLAY-${crypto.randomBytes(4).toString('hex')}`;
  const replayPacket = makePacket(sender, replayToken);
  sender.send(replayPacket);
  const firstRound = await Promise.all(receivers.map(client => client.waitFor(replayToken)));
  await new Promise(resolve => setTimeout(resolve, 180));
  const replayBefore = receivers.map(client => client.rejected.replay);
  sender.send(replayPacket);
  await new Promise(resolve => setTimeout(resolve, 180));
  const duplicateRejected = receivers.filter((client, index) => client.rejected.replay > replayBefore[index]).length;
  check(firstRound.every(Boolean) && duplicateRejected === 9, 'Paquete duplicado aceptado una vez', `${duplicateRejected}/9 receptores marcaron y descartaron la repetición`);

  const wrong = new Client(configs[0], 0, 'Clave-incorrecta');
  const wrongAccepted = await wrong.connect(`ws://127.0.0.1:${port}`, true);
  check(!wrongAccepted, 'Clave incorrecta rechazada por el relé', 'no se recibió OK ni acceso a la sala');

  const extras = [];
  for (let i = 0; i < 54; i++) {
    const client = new Client(configs[0], 0, `Capacidad-${i + 1}`);
    if (!await client.connect(`ws://127.0.0.1:${port}`)) throw new Error(`Fallo antes de llenar el cupo: ${i + 1}`);
    extras.push(client);
  }
  const over = new Client(configs[0], 0, 'Sobre-el-limite');
  const overAccepted = await over.connect(`ws://127.0.0.1:${port}`);
  check(extras.length === 54 && !overAccepted, 'Límite de sala respetado', '64 conexiones aceptadas; la conexión 65 fue rechazada');

  const summary = {
    completedAt: new Date().toISOString(),
    durationMs: Date.now() - start,
    totalClients: 40,
    connected: 40,
    deliveries: totalDeliveries,
    forwardedPackets: meshForwardedPackets,
    passed: results.every(result => result.ok),
    checks: results,
    platforms: CELLS.map((cell, index) => ({ cell, android: 7, windows: 3, clients: cellClients[index].length }))
  };
  fs.writeFileSync(REPORT, renderReport(summary), 'utf8');
  console.log(JSON.stringify(summary, null, 2));
  console.log(`\nInforme HTML: ${REPORT}`);
}

main().catch(error => {
  results.push({ name: 'Ejecución de integración completada', ok: false, detail: error.message });
  const summary = { completedAt: new Date().toISOString(), durationMs: 0, totalClients: 40, connected: clients.length, deliveries: 0, passed: false, checks: results, platforms: CELLS.map(cell => ({ cell, android: 7, windows: 3, clients: 0 })) };
  try { fs.writeFileSync(REPORT, renderReport(summary), 'utf8'); } catch {}
  console.error(error.stack || error);
  process.exitCode = 1;
}).finally(() => {
  for (const client of clients) client.close();
  if (relay && relay.exitCode === null) relay.kill();
});
