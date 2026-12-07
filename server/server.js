// VIPLHIM Relay & Distribution Server (Cero dependencias externas, Node.js 18+)
// Uso: ROOMS='{"ROOM_HEX":"KEY_HEX"}' PORT=8080 node server.js
const http = require('http');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

const ROOMS = JSON.parse(process.env.ROOMS || '{}');
const PORT = parseInt(process.env.PORT || '8080', 10);
const HOST = process.env.HOST || '0.0.0.0';
const WEB_DIR = process.env.WEB_DIR || path.join(__dirname, '..', 'web');
const APK_PATH = process.env.APK_PATH || path.join(WEB_DIR, 'viplhim.apk');
const MAX_FRAME = 4096;
const MAX_PER_SEC = 120;
const MAX_PEERS_PER_ROOM = 64;
const WS_GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';

const rooms = new Map(); // roomId -> Set<socket>

function authOk(room, ts, mac) {
  const key = ROOMS[room];
  if (!key || !/^[0-9a-f]{64}$/i.test(key) || !Number.isFinite(ts) || !/^[0-9a-f]{64}$/i.test(mac)) return false;
  if (Math.abs(Date.now() / 1000 - ts) > 120) return false;
  const exp = crypto.createHmac('sha256', Buffer.from(key, 'hex')).update(`${room}|${ts}`).digest('hex');
  const a = Buffer.from(exp);
  const b = Buffer.from(mac);
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

function wsFrame(opcode, payloadBuf) {
  const len = payloadBuf.length;
  let hdr;
  if (len < 126) {
    hdr = Buffer.alloc(2);
    hdr[0] = 0x80 | opcode;
    hdr[1] = len;
  } else if (len < 65536) {
    hdr = Buffer.alloc(4);
    hdr[0] = 0x80 | opcode;
    hdr[1] = 126;
    hdr.writeUInt16BE(len, 2);
  } else {
    hdr = Buffer.alloc(10);
    hdr[0] = 0x80 | opcode;
    hdr[1] = 127;
    hdr.writeBigUInt64BE(BigInt(len), 2);
  }
  return Buffer.concat([hdr, payloadBuf]);
}

function sendText(socket, text) {
  if (!socket.destroyed) socket.write(wsFrame(0x1, Buffer.from(text, 'utf8')));
}

function sendBinary(socket, buf) {
  if (!socket.destroyed) socket.write(wsFrame(0x2, buf));
}

function serveFile(res, filePath, contentType) {
  fs.readFile(filePath, (err, data) => {
    if (err) {
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
      return res.end('No encontrado');
    }
    res.writeHead(200, { 'Content-Type': contentType, 'Cache-Control': 'no-cache' });
    res.end(data);
  });
}

const server = http.createServer((req, res) => {
  const urlPath = (req.url || '/').split('?')[0];
  if (urlPath === '/health') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ ok: true, rooms: rooms.size }));
  }
  if (urlPath === '/' || urlPath === '/j' || urlPath === '/j/') {
    return serveFile(res, path.join(WEB_DIR, 'j', 'index.html'), 'text/html; charset=utf-8');
  }
  if (urlPath === '/.well-known/assetlinks.json') {
    return serveFile(res, path.join(WEB_DIR, '.well-known', 'assetlinks.json'), 'application/json');
  }
  if (urlPath === '/viplhim.apk') {
    if (!fs.existsSync(APK_PATH)) {
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
      return res.end('APK aún no cargado en el servidor.');
    }
    const stat = fs.statSync(APK_PATH);
    res.writeHead(200, {
      'Content-Type': 'application/vnd.android.package-archive',
      'Content-Length': stat.size,
      'Content-Disposition': 'attachment; filename="VIPLHIM.apk"'
    });
    return fs.createReadStream(APK_PATH).pipe(res);
  }
  res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
  res.end('VIPLHIM Relay activo');
});

server.on('upgrade', (req, socket) => {
  const key = req.headers['sec-websocket-key'];
  const keyBytes = typeof key === 'string' ? Buffer.from(key, 'base64') : Buffer.alloc(0);
  const connection = (req.headers.connection || '').toLowerCase().split(/\s*,\s*/);
  if (
    (req.headers.upgrade || '').toLowerCase() !== 'websocket' ||
    !connection.includes('upgrade') ||
    req.headers['sec-websocket-version'] !== '13' ||
    keyBytes.length !== 16 ||
    keyBytes.toString('base64') !== key
  ) return socket.destroy();
  const accept = crypto.createHash('sha1').update(key + WS_GUID).digest('base64');
  socket.write(
    'HTTP/1.1 101 Switching Protocols\r\n' +
    'Upgrade: websocket\r\n' +
    'Connection: Upgrade\r\n' +
    `Sec-WebSocket-Accept: ${accept}\r\n\r\n`
  );

  let room = null;
  let count = 0;
  let t0 = Date.now();
  let buf = Buffer.alloc(0);

  const timer = setTimeout(() => {
    if (!room) socket.destroy();
  }, 5000);

  function cleanup() {
    clearTimeout(timer);
    if (room && rooms.has(room)) {
      rooms.get(room).delete(socket);
      if (rooms.get(room).size === 0) rooms.delete(room);
    }
  }

  socket.on('close', cleanup);
  socket.on('error', cleanup);

  socket.on('data', (chunk) => {
    buf = Buffer.concat([buf, chunk]);
    while (buf.length >= 2) {
      const b0 = buf[0];
      const b1 = buf[1];
      if ((b0 & 0x80) === 0 || (b0 & 0x70) !== 0 || (b1 & 0x80) === 0) return socket.destroy();
      const opcode = b0 & 0x0f;
      if (![0x1, 0x2, 0x8, 0x9, 0xA].includes(opcode)) return socket.destroy();
      let len = b1 & 0x7f;
      let offset = 2;

      if (len === 126) {
        if (buf.length < 4) return;
        len = buf.readUInt16BE(2);
        offset = 4;
      } else if (len === 127) {
        if (buf.length < 10) return;
        const wideLen = buf.readBigUInt64BE(2);
        if (wideLen > BigInt(MAX_FRAME)) return socket.destroy();
        len = Number(wideLen);
        offset = 10;
      }

      if (len > MAX_FRAME) return socket.destroy();
      if (opcode >= 0x8 && len > 125) return socket.destroy();
      const maskLen = 4;
      if (buf.length < offset + maskLen + len) return;

      const payload = Buffer.alloc(len);
      const mask = buf.subarray(offset, offset + 4);
      const raw = buf.subarray(offset + 4, offset + 4 + len);
      for (let i = 0; i < len; i++) payload[i] = raw[i] ^ mask[i % 4];
      buf = buf.subarray(offset + maskLen + len);

      if (opcode === 0x8) return socket.destroy(); // Close
      if (opcode === 0x9) {
        if (!socket.destroyed) socket.write(wsFrame(0xA, payload)); // Pong
        continue;
      }
      if (opcode === 0xA) continue; // Pong

      if (!room) {
        if (opcode !== 0x1) return socket.destroy();
        const parts = payload.toString('utf8').split(' ');
        if (parts[0] !== 'AUTH' || !authOk(parts[1], Number(parts[2]), parts[3] || '')) {
          return socket.destroy();
        }
        room = parts[1];
        if (!rooms.has(room)) rooms.set(room, new Set());
        if (rooms.get(room).size >= MAX_PEERS_PER_ROOM) return socket.destroy();
        clearTimeout(timer);
        rooms.get(room).add(socket);
        sendText(socket, 'OK');
        continue;
      }

      if (opcode !== 0x2) continue; // Solo paquetes binarios cifrados
      const now = Date.now();
      if (now - t0 > 1000) {
        t0 = now;
        count = 0;
      }
      if (++count > MAX_PER_SEC) continue;

      for (const peer of rooms.get(room)) {
        if (peer !== socket && !peer.destroyed) sendBinary(peer, payload);
      }
    }
  });
});

if (require.main === module) {
  server.listen(PORT, HOST, () => {
    console.log(`VIPLHIM relay & web escuchando en ${HOST}:${PORT}`);
  });
}

module.exports = { server, authOk };
