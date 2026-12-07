"use strict";

const $ = (id) => document.getElementById(id);
const ui = {
  invite: $("invite"), load: $("loadInvite"), group: $("groupInfo"), name: $("displayName"),
  channel: $("channel"), connect: $("connect"), disconnect: $("disconnect"), status: $("status"),
  messages: $("messages"), message: $("message"), send: $("send"), install: $("install")
};
const enc = new TextEncoder();
const dec = new TextDecoder();
let invitation = null;
let socket = null;
let channelKeys = new Map();
let senderId = crypto.getRandomValues(new Uint32Array(1))[0] | 0;
if (!senderId) senderId = 1;
let epoch = crypto.getRandomValues(new Uint16Array(1))[0] || 1;
let sequence = 0;
const identities = new Map();
const replay = new Map();
let installPrompt = null;

function setStatus(text, good = false) {
  ui.status.textContent = text;
  ui.status.style.color = good ? "#37c992" : "#69c9db";
}

function decodeBase64Url(value) {
  const normalized = value.replace(/-/g, "+").replace(/_/g, "/");
  const binary = atob(normalized + "=".repeat((4 - normalized.length % 4) % 4));
  return Uint8Array.from(binary, (ch) => ch.charCodeAt(0));
}

function extractInvite(value) {
  const text = value.trim();
  const d = text.match(/[?&]d=([A-Za-z0-9_=-]+)/);
  if (d) return d[1];
  const hash = text.lastIndexOf("#");
  const payload = hash >= 0 ? text.slice(hash + 1) : text;
  return payload.replace(/[^A-Za-z0-9_=-].*$/, "");
}

async function readInvitation(value) {
  const payload = extractInvite(value);
  if (!payload) throw new Error("Pegá el enlace o el código de invitación.");
  const data = JSON.parse(dec.decode(decodeBase64Url(payload)));
  if (!data.o || !data.m || !Array.isArray(data.c)) throw new Error("El formato de invitación no es válido.");
  if (Number(data.x) > 0 && Number(data.x) < Date.now()) throw new Error("La invitación venció. Pedile al operador una nueva.");

  const master = decodeBase64Url(data.m);
  if (master.length !== 32) throw new Error("La clave del grupo no tiene el formato esperado.");
  const channels = data.c.map((c) => ({
    id: Number(c.n), name: String(c.nm || `Canal ${c.n}`), url: String(c.s || ""),
    material: Number(c.n) === 1 ? master : (c.k ? decodeBase64Url(c.k) : null)
  })).filter((c) => Number.isInteger(c.id) && c.id > 0 && c.material?.length === 32);
  const usable = channels.filter((c) => c.url.toLowerCase().startsWith("wss://"));
  if (!usable.length) throw new Error("Esta invitación no tiene una centralita WSS. Configurá una centralita o usá VIPLHIM cerca desde Android.");
  return { name: String(data.o), role: String(data.r || "Integrante"), master, channels: usable };
}

async function hmac(keyBytes, data) {
  const key = await crypto.subtle.importKey("raw", keyBytes, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return new Uint8Array(await crypto.subtle.sign("HMAC", key, data));
}

function joinBytes(...values) {
  const length = values.reduce((sum, value) => sum + value.length, 0);
  const out = new Uint8Array(length);
  let offset = 0;
  for (const value of values) { out.set(value, offset); offset += value.length; }
  return out;
}

async function derive(ikm, label) {
  const prk = await hmac(new Uint8Array(32), ikm);
  return hmac(prk, joinBytes(enc.encode(label), new Uint8Array([1])));
}

function hex(bytes) { return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join(""); }
function shortName(value) {
  let out = "";
  for (const ch of Array.from(value.trim())) {
    if (enc.encode(out + ch).length > 16) break;
    out += ch;
  }
  return out || "PC";
}

async function channelCrypto(channelId) {
  const channel = invitation.channels.find((item) => item.id === channelId);
  if (!channel) throw new Error("El canal no está incluido en esta invitación.");
  const roomBytes = await derive(channel.material, `viplhim-room-${channel.id}`);
  const serverKey = await derive(channel.material, `viplhim-srv-${channel.id}`);
  const audioKey = await derive(channel.material, `viplhim-aud-${channel.id}`);
  const aes = await crypto.subtle.importKey("raw", audioKey, { name: "AES-GCM" }, false, ["encrypt", "decrypt"]);
  return { ...channel, room: hex(roomBytes).slice(0, 16), serverKey, aes };
}

function makeAuthHeader(type, channel, origin, seq, packetEpoch) {
  const out = new ArrayBuffer(13);
  const view = new DataView(out);
  view.setUint8(0, 1); view.setUint8(1, type); view.setUint8(2, channel);
  view.setInt32(3, origin, false); view.setInt32(7, seq, false); view.setUint16(11, packetEpoch, false);
  return new Uint8Array(out);
}

function nonce(origin, seq, packetEpoch) {
  const out = new ArrayBuffer(12);
  const view = new DataView(out);
  view.setInt32(0, origin, false); view.setInt32(4, seq, false); view.setUint16(8, packetEpoch, false); view.setUint16(10, 0, false);
  return new Uint8Array(out);
}

async function encodePacket(type, channel, plain, cryptoContext) {
  if (++sequence >= 0x7fffffff) throw new Error("Reiniciá la sesión para renovar el contador de mensajes.");
  const seq = sequence;
  const aad = makeAuthHeader(type, channel, senderId, seq, epoch);
  const cipher = new Uint8Array(await crypto.subtle.encrypt({ name: "AES-GCM", iv: nonce(senderId, seq, epoch), additionalData: aad, tagLength: 128 }, cryptoContext.aes, plain));
  const macInput = joinBytes(aad, new Uint8Array([cipher.length >>> 8, cipher.length & 255]), cipher);
  const mac = (await hmac(channelKeys.networkMac, macInput)).slice(0, 8);
  const packet = new ArrayBuffer(16 + cipher.length + mac.length);
  const view = new DataView(packet);
  view.setUint8(0, 1); view.setUint8(1, type); view.setUint8(2, channel); view.setUint8(3, 8);
  view.setInt32(4, senderId, false); view.setInt32(8, seq, false); view.setUint16(12, epoch, false);
  view.setUint16(14, cipher.length, false);
  new Uint8Array(packet, 16, cipher.length).set(cipher);
  new Uint8Array(packet, 16 + cipher.length).set(mac);
  return packet;
}

function acceptReplay(origin, packetEpoch, seq) {
  const previous = replay.get(origin);
  if (!previous || previous.epoch !== packetEpoch) {
    if (previous) {
      const delta = ((packetEpoch - previous.epoch + 32768) & 65535) - 32768;
      if (delta < 0) return false;
    }
    replay.set(origin, { epoch: packetEpoch, max: seq, bits: 1n });
    return true;
  }
  const state = previous;
  const distance = seq - state.max;
  if (distance > 0) {
    state.bits = distance >= 64 ? 1n : ((state.bits << BigInt(distance)) | 1n) & ((1n << 64n) - 1n);
    state.max = seq;
    return true;
  }
  const back = -distance;
  if (back >= 64) return false;
  const mask = 1n << BigInt(back);
  if ((state.bits & mask) !== 0n) return false;
  state.bits |= mask;
  return true;
}

function appendMessage(name, value, own = false) {
  const item = document.createElement("div");
  item.className = "message";
  const title = document.createElement("b");
  title.textContent = own ? `${name} · vos` : name;
  const body = document.createElement("div");
  body.textContent = value;
  item.append(title, body);
  ui.messages.append(item);
  ui.messages.scrollTop = ui.messages.scrollHeight;
}

async function receivePacket(raw) {
  const packet = new Uint8Array(raw);
  if (packet.length < 24) return;
  const view = new DataView(raw);
  const version = view.getUint8(0), type = view.getUint8(1), channel = view.getUint8(2);
  const origin = view.getInt32(4, false), seq = view.getInt32(8, false), packetEpoch = view.getUint16(12, false);
  const length = view.getUint16(14, false);
  if (version !== 1 || packet.length !== 16 + length + 8) return;
  const context = channelKeys.channels.get(channel);
  if (!context) return;
  const cipher = packet.slice(16, 16 + length);
  const macInput = joinBytes(makeAuthHeader(type, channel, origin, seq, packetEpoch), new Uint8Array([length >>> 8, length & 255]), cipher);
  const expected = (await hmac(channelKeys.networkMac, macInput)).slice(0, 8);
  const received = packet.slice(16 + length);
  let difference = 0;
  for (let i = 0; i < 8; i++) difference |= expected[i] ^ received[i];
  if (difference !== 0 || !acceptReplay(origin, packetEpoch, seq)) return;
  const aad = makeAuthHeader(type, channel, origin, seq, packetEpoch);
  let plain;
  try {
    plain = new Uint8Array(await crypto.subtle.decrypt({ name: "AES-GCM", iv: nonce(origin, seq, packetEpoch), additionalData: aad, tagLength: 128 }, context.aes, cipher));
  } catch (_) { return; }

  if (type === 3 && plain.length >= 62) {
    const nameLength = plain[0];
    if (nameLength > 0 && 1 + nameLength + 60 <= plain.length) identities.set(origin, dec.decode(plain.slice(1, 1 + nameLength)));
    return;
  }
  if (type === 5 && plain.length <= 160) {
    appendMessage(identities.get(origin) || `ID ${hex(new Uint8Array(new Int32Array([origin]).buffer))}`, dec.decode(plain));
  }
}

function updateChannels() {
  ui.channel.replaceChildren();
  for (const channel of invitation.channels) {
    const option = document.createElement("option");
    option.value = String(channel.id);
    option.textContent = `${channel.id}. ${channel.name}`;
    ui.channel.append(option);
  }
  ui.channel.disabled = false;
  ui.connect.disabled = false;
}

ui.load.addEventListener("click", async () => {
  try {
    invitation = await readInvitation(ui.invite.value);
    channelKeys = { networkMac: await derive(invitation.master, "viplhim-net"), channels: new Map() };
    for (const channel of invitation.channels) channelKeys.channels.set(channel.id, await channelCrypto(channel.id));
    ui.group.textContent = `${invitation.name} · ${invitation.role} · ${invitation.channels.length} canal(es) con centralita`;
    updateChannels();
    ui.invite.value = "";
    if (location.hash) history.replaceState(null, "", location.pathname + location.search);
    setStatus("Invitación cargada en memoria. Elegí un canal para conectar.", true);
  } catch (error) {
    setStatus(error.message || "No se pudo abrir la invitación.");
  }
});

function selectedChannelId() { return Number(ui.channel.value); }

async function connect() {
  const context = channelKeys.channels.get(selectedChannelId());
  if (!context) return setStatus("Elegí un canal con centralita.");
  if (!crypto.subtle || !window.isSecureContext) return setStatus("El cifrado del navegador requiere HTTPS.");
  if (socket) socket.close();
  setStatus(`Conectando a ${context.name}…`);
  socket = new WebSocket(context.url);
  socket.binaryType = "arraybuffer";
  socket.onopen = async () => {
    try {
      const timestamp = Math.floor(Date.now() / 1000);
      const digest = await hmac(context.serverKey, enc.encode(`${context.room}|${timestamp}`));
      socket.send(`AUTH ${context.room} ${timestamp} ${hex(digest)}`);
    } catch (error) { setStatus(error.message || "No se pudo autenticar la centralita."); }
  };
  socket.onmessage = async (event) => {
    if (typeof event.data === "string") {
      if (event.data === "OK") {
        setStatus(`Conectado · ${context.name}`, true);
        ui.message.disabled = false; ui.send.disabled = false; ui.disconnect.disabled = false; ui.connect.disabled = true;
        await announceIdentity();
      } else {
        setStatus("La centralita rechazó la conexión.");
      }
      return;
    }
    try { await receivePacket(event.data); } catch (_) {}
  };
  socket.onerror = () => setStatus("No se pudo conectar. Revisá la Wi‑Fi privada y el WSS de la centralita.");
  socket.onclose = () => {
    ui.message.disabled = true; ui.send.disabled = true; ui.disconnect.disabled = true; ui.connect.disabled = !invitation;
    if (socket) setStatus("Desconectado");
  };
}

async function sendPacket(type, channelId, plain) {
  if (!socket || socket.readyState !== WebSocket.OPEN) throw new Error("No hay una centralita conectada.");
  const context = channelKeys.channels.get(channelId);
  if (!context) throw new Error("Ese canal no está disponible.");
  socket.send(await encodePacket(type, channelId, plain, context));
}

async function announceIdentity() {
  try {
    const name = shortName(ui.name.value);
    const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
    const pub = new Uint8Array(await crypto.subtle.exportKey("spki", pair.publicKey));
    const nameBytes = enc.encode(name);
    const payload = joinBytes(new Uint8Array([nameBytes.length]), nameBytes, pub);
    for (const channel of invitation.channels) await sendPacket(3, channel.id, payload);
  } catch (_) { /* El texto cifrado funciona aunque no se publique una identidad. */ }
}

ui.connect.addEventListener("click", connect);
ui.disconnect.addEventListener("click", () => { const current = socket; socket = null; current?.close(); });
ui.channel.addEventListener("change", () => {
  if (socket && socket.readyState === WebSocket.OPEN) { const current = socket; socket = null; current.close(); }
  ui.connect.disabled = !invitation;
});
ui.send.addEventListener("click", async () => {
  const text = ui.message.value.trim();
  if (!text) return;
  try {
    const value = shortMessage(text);
    await sendPacket(5, selectedChannelId(), enc.encode(value));
    appendMessage(shortName(ui.name.value), value, true);
    ui.message.value = "";
  } catch (error) { setStatus(error.message || "No se pudo enviar."); }
});
ui.message.addEventListener("keydown", (event) => {
  if (event.key === "Enter" && !event.shiftKey) { event.preventDefault(); ui.send.click(); }
});

function shortMessage(value) {
  let result = "";
  for (const ch of Array.from(value)) { if (enc.encode(result + ch).length > 160) break; result += ch; }
  return result;
}

window.addEventListener("beforeinstallprompt", (event) => {
  event.preventDefault(); installPrompt = event; ui.install.classList.remove("hidden");
});
ui.install.addEventListener("click", async () => {
  if (!installPrompt) return;
  installPrompt.prompt(); await installPrompt.userChoice; installPrompt = null; ui.install.classList.add("hidden");
});
if ("serviceWorker" in navigator) navigator.serviceWorker.register("./sw.js").catch(() => {});
if (location.hash.length > 1) ui.invite.value = location.href;
try { ui.name.value = localStorage.getItem("viplhim.pc.name") || ""; } catch (_) {}
ui.name.addEventListener("change", () => { try { localStorage.setItem("viplhim.pc.name", shortName(ui.name.value)); } catch (_) {} });

if (!window.isSecureContext || !crypto.subtle) setStatus("Abrí VIPLHIM desde una dirección HTTPS segura.");
