// BM skin and icon - sync server. Node 18+, no dependencies.
//   node server.js            (PORT=8787, DATA=./data, BM_ALLOW_OFFLINE=0|1)
// Put it behind HTTPS (nginx/Caddy/Cloudflare) before using it over the internet.
'use strict';
const http = require('http');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

const PORT = +process.env.PORT || 8787;
const DATA = process.env.DATA || path.join(__dirname, 'data');
const ALLOW_OFFLINE = process.env.BM_ALLOW_OFFLINE === '1';   // accept cracked/offline accounts (cannot be verified)
const TTL_MS = 15 * 60 * 1000;                                // "online" = seen within last 15 min
const MAX_SKIN = 64 * 1024;
fs.mkdirSync(path.join(DATA, 'skins'), { recursive: true });

const challenges = new Map();   // challenge -> expiry
const users = new Map();        // uuid -> {name, sha, slim, seen}
const tokens = new Map();       // token -> uuid
const hits = new Map();         // ip -> {n, t}

const norm = u => String(u).replace(/-/g, '').toLowerCase();
const dash = h => h.replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, '$1-$2-$3-$4-$5');
function offlineUuid(name) {
  const b = crypto.createHash('md5').update('OfflinePlayer:' + name).digest();
  b[6] = (b[6] & 0x0f) | 0x30; b[8] = (b[8] & 0x3f) | 0x80;
  return b.toString('hex');
}
function isSkinPng(buf) {
  if (buf.length > MAX_SKIN || buf.length < 33) return false;
  if (buf.readUInt32BE(0) !== 0x89504e47 || buf.readUInt32BE(4) !== 0x0d0a1a0a) return false;
  if (buf.toString('ascii', 12, 16) !== 'IHDR') return false;
  const w = buf.readUInt32BE(16), h = buf.readUInt32BE(20);
  return w === 64 && (h === 64 || h === 32);
}
function limited(ip) {
  const now = Date.now(); const e = hits.get(ip);
  if (!e || now - e.t > 60000) { hits.set(ip, { n: 1, t: now }); return false; }
  return ++e.n > 120;
}
function body(req) {
  return new Promise((res, rej) => {
    let n = 0; const ch = [];
    req.on('data', c => { n += c.length; if (n > 200 * 1024) { rej(new Error('too large')); req.destroy(); } else ch.push(c); });
    req.on('end', () => { try { res(JSON.parse(Buffer.concat(ch).toString() || '{}')); } catch (e) { rej(e); } });
  });
}
function send(res, code, obj) {
  const s = JSON.stringify(obj);
  res.writeHead(code, { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(s) });
  res.end(s);
}
async function verifyOwner(uuid, name, challenge) {
  const exp = challenges.get(challenge);
  if (!exp || exp < Date.now()) return false;
  challenges.delete(challenge);
  const url = 'https://sessionserver.mojang.com/session/minecraft/hasJoined?username=' +
    encodeURIComponent(name) + '&serverId=' + encodeURIComponent(challenge);
  try {
    const r = await fetch(url, { signal: AbortSignal.timeout(8000) });
    if (r.status === 200) { const j = await r.json(); return norm(j.id) === uuid; }
  } catch (_) {}
  return ALLOW_OFFLINE && uuid === offlineUuid(name);
}

const server = http.createServer(async (req, res) => {
  try {
    const ip = req.socket.remoteAddress;
    if (limited(ip)) return send(res, 429, { error: 'rate limit' });
    const u = new URL(req.url, 'http://x');

    if (req.method === 'GET' && u.pathname === '/v1/challenge') {
      const c = crypto.randomBytes(16).toString('hex');
      challenges.set(c, Date.now() + 60000);
      return send(res, 200, { challenge: c });
    }
    if (req.method === 'POST' && u.pathname === '/v1/register') {
      const b = await body(req);
      const uuid = norm(b.uuid || ''), name = String(b.name || '');
      if (!/^[0-9a-f]{32}$/.test(uuid) || !/^\w{1,16}$/.test(name)) return send(res, 400, { error: 'bad profile' });
      if (!(await verifyOwner(uuid, name, String(b.challenge || '')))) return send(res, 403, { error: 'ownership not verified' });
      let sha = users.get(uuid)?.sha || '', slim = !!b.slim;
      if (b.skin) {
        const png = Buffer.from(String(b.skin), 'base64');
        if (!isSkinPng(png)) return send(res, 400, { error: 'skin must be a 64x64 or 64x32 PNG up to 64 KB' });
        sha = crypto.createHash('sha256').update(png).digest('hex').slice(0, 40);
        const f = path.join(DATA, 'skins', sha + '.png');
        if (!fs.existsSync(f)) fs.writeFileSync(f, png);
      }
      users.set(uuid, { name, sha, slim, seen: Date.now() });
      const token = crypto.randomBytes(24).toString('hex');
      tokens.set(token, uuid);
      return send(res, 200, { token });
    }
    if (req.method === 'POST' && u.pathname === '/v1/ping') {
      const b = await body(req); const id = tokens.get(String(b.token || ''));
      if (!id || !users.has(id)) return send(res, 404, { error: 'unknown token' });
      users.get(id).seen = Date.now();
      return send(res, 200, { ok: true });
    }
    if (req.method === 'POST' && u.pathname === '/v1/query') {
      const b = await body(req); const out = {}; const now = Date.now();
      for (const raw of (Array.isArray(b.uuids) ? b.uuids.slice(0, 200) : [])) {
        const id = norm(raw); const e = users.get(id);
        if (e && now - e.seen < TTL_MS) out[dash(id)] = { skin: e.sha || null, slim: e.slim };
      }
      return send(res, 200, { users: out });
    }
    const m = req.method === 'GET' && u.pathname.match(/^\/v1\/skin\/([0-9a-f]{40})\.png$/);
    if (m) {
      const f = path.join(DATA, 'skins', m[1] + '.png');
      if (!fs.existsSync(f)) return send(res, 404, { error: 'no skin' });
      const buf = fs.readFileSync(f);
      res.writeHead(200, { 'Content-Type': 'image/png', 'Content-Length': buf.length, 'Cache-Control': 'public, max-age=31536000, immutable' });
      return res.end(buf);
    }
    send(res, 404, { error: 'not found' });
  } catch (e) { send(res, 400, { error: String(e.message || e) }); }
});

setInterval(() => {
  const now = Date.now();
  for (const [c, t] of challenges) if (t < now) challenges.delete(c);
  for (const [id, e] of users) if (now - e.seen > TTL_MS * 4) { users.delete(id); }
  for (const [t, id] of tokens) if (!users.has(id)) tokens.delete(t);
}, 60000).unref();

if (require.main === module) server.listen(PORT, () => console.log('BM sync server on :' + PORT + (ALLOW_OFFLINE ? ' (offline accounts allowed)' : '')));
module.exports = server;
