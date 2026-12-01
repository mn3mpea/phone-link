// Phone Link command backend (Cloudflare Worker).
// Only a caller holding API_KEY can issue commands. Every command is signed
// with SIGN_KEY (HMAC-SHA256); the phone rejects anything unsigned, replayed or expired.
const enc = new TextEncoder();
const b64u = (buf) => btoa(String.fromCharCode(...new Uint8Array(buf))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const b64uStr = (s) => b64u(enc.encode(s));

async function hmac(key, msg) {
  const k = await crypto.subtle.importKey('raw', enc.encode(key), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return b64u(await crypto.subtle.sign('HMAC', k, enc.encode(msg)));
}
function safeEq(a, b) {
  if (a.length !== b.length) return false;
  let r = 0;
  for (let i = 0; i < a.length; i++) r |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return r === 0;
}
const json = (o, s = 200) => new Response(JSON.stringify(o), { status: s, headers: { 'content-type': 'application/json' } });

function bearer(req) {
  const h = req.headers.get('authorization') || '';
  return h.startsWith('Bearer ') ? h.slice(7) : '';
}
async function isApi(req, env) { return safeEq(bearer(req), env.API_KEY); }
// Device auth: HMAC(SIGN_KEY, "device") sent as bearer.
async function isDevice(req, env) { return safeEq(bearer(req), await hmac(env.SIGN_KEY, 'device')); }

// ---- FCM v1 ----
function pemToDer(pem) {
  const b = pem.replace(/-----[^-]+-----/g, '').replace(/\s+/g, '');
  const raw = atob(b); const u = new Uint8Array(raw.length);
  for (let i = 0; i < raw.length; i++) u[i] = raw.charCodeAt(i);
  return u.buffer;
}
async function fcmAccessToken(env) {
  const cached = await env.KV.get('fcm_access', 'json');
  if (cached && cached.exp > Date.now() + 120000) return cached.token;
  const sa = JSON.parse(env.FCM_SERVICE_ACCOUNT);
  const now = Math.floor(Date.now() / 1000);
  const head = b64uStr(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
  const claim = b64uStr(JSON.stringify({ iss: sa.client_email, scope: 'https://www.googleapis.com/auth/firebase.messaging', aud: sa.token_uri, iat: now, exp: now + 3600 }));
  const key = await crypto.subtle.importKey('pkcs8', pemToDer(sa.private_key), { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['sign']);
  const sig = b64u(await crypto.subtle.sign('RSASSA-PKCS1-v1_5', key, enc.encode(head + '.' + claim)));
  const r = await fetch(sa.token_uri, { method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded' }, body: 'grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer&assertion=' + head + '.' + claim + '.' + sig });
  const t = await r.json();
  if (!t.access_token) throw new Error('fcm auth failed');
  await env.KV.put('fcm_access', JSON.stringify({ token: t.access_token, exp: Date.now() + (t.expires_in || 3600) * 1000 }));
  return t.access_token;
}
async function sendFcm(env, deviceToken, data) {
  const sa = JSON.parse(env.FCM_SERVICE_ACCOUNT);
  const at = await fcmAccessToken(env);
  const r = await fetch(`https://fcm.googleapis.com/v1/projects/${sa.project_id}/messages:send`, {
    method: 'POST',
    headers: { authorization: 'Bearer ' + at, 'content-type': 'application/json' },
    body: JSON.stringify({ message: { token: deviceToken, data, android: { priority: 'HIGH', ttl: '3600s' } } }),
  });
  return { ok: r.ok, status: r.status, body: (await r.text()).slice(0, 300) };
}

// ---- commands ----
async function nextSeq(env) {
  const n = parseInt((await env.KV.get('seq')) || '0', 10) + 1;
  await env.KV.put('seq', String(n));
  return n;
}
async function buildCommand(env, c) {
  const seq = await nextSeq(env);
  const now = Date.now();
  const body = { seq, iat: now, exp: now + 6 * 3600 * 1000, type: c.type };
  // Pass only known fields.
  for (const k of ['at', 'label', 'text', 'audio', 'loop', 'snooze', 'id', 'sound']) if (c[k] !== undefined) body[k] = c[k];
  if (typeof body.at === 'string') body.at = Date.parse(body.at);
  if (typeof c.in_seconds === 'number') body.at = now + c.in_seconds * 1000;
  if (c.type === 'alarm' || c.type === 'voice') {
    if (typeof body.at !== 'number' || isNaN(body.at)) throw new Error('at (epoch ms) required');
    // Command may be issued days ahead: keep it fetchable until shortly after it fires.
    body.exp = Math.max(body.exp, body.at + 3600 * 1000);
  }
  const payload = JSON.stringify(body);
  return { seq, payload, sig: await hmac(env.SIGN_KEY, payload) };
}

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const p = url.pathname;
    try {
      if (p === '/health') return json({ ok: true });

      // Device registers its FCM token.
      if (p === '/register' && req.method === 'POST') {
        if (!(await isDevice(req, env))) return json({ error: 'unauthorized' }, 401);
        const { token, model } = await req.json();
        if (!token || token.length < 50) return json({ error: 'bad token' }, 400);
        await env.KV.put('device', JSON.stringify({ token, model: model || '', at: Date.now() }));
        return json({ ok: true });
      }

      // Device pulls commands it may have missed (safety net).
      if (p === '/pending' && req.method === 'GET') {
        if (!(await isDevice(req, env))) return json({ error: 'unauthorized' }, 401);
        const after = parseInt(url.searchParams.get('after') || '0', 10);
        const list = await env.KV.list({ prefix: 'cmd:' });
        const out = [];
        for (const k of list.keys) {
          const v = await env.KV.get(k.name, 'json');
          if (v && v.seq > after) out.push(v);
        }
        out.sort((a, b) => a.seq - b.seq);
        return json({ commands: out.slice(-50) });
      }

      // Device reports status.
      if (p === '/report' && req.method === 'POST') {
        if (!(await isDevice(req, env))) return json({ error: 'unauthorized' }, 401);
        const ev = await req.json();
        const rec = { seq: ev.seq || 0, event: String(ev.event || '').slice(0, 40), note: String(ev.note || '').slice(0, 120), at: Date.now() };
        await env.KV.put('evt:' + String(rec.at).padStart(15, '0') + ':' + Math.random().toString(36).slice(2, 6), JSON.stringify(rec), { expirationTtl: 7 * 86400 });
        return json({ ok: true });
      }

      // Audio for voice notes. Upload with API key, fetch with device key.
      if (p.startsWith('/audio/')) {
        const id = p.slice(7);
        if (!/^[a-zA-Z0-9_-]{1,40}$/.test(id)) return json({ error: 'bad id' }, 400);
        if (req.method === 'PUT') {
          if (!(await isApi(req, env))) return json({ error: 'unauthorized' }, 401);
          const buf = await req.arrayBuffer();
          if (buf.byteLength > 20 * 1024 * 1024) return json({ error: 'too big' }, 413);
          await env.KV.put('audio:' + id, buf, { expirationTtl: 30 * 86400 });
          return json({ ok: true, id, bytes: buf.byteLength });
        }
        if (req.method === 'GET') {
          if (!(await isDevice(req, env))) return json({ error: 'unauthorized' }, 401);
          const buf = await env.KV.get('audio:' + id, 'arrayBuffer');
          if (!buf) return json({ error: 'not found' }, 404);
          return new Response(buf, { headers: { 'content-type': 'application/octet-stream' } });
        }
      }

      // From here: Instinct only.
      if (!(await isApi(req, env))) return json({ error: 'unauthorized' }, 401);

      if (p === '/command' && req.method === 'POST') {
        const c = await req.json();
        if (!['alarm', 'notify', 'voice', 'cancel', 'ping'].includes(c.type)) return json({ error: 'unknown type' }, 400);
        const dev = await env.KV.get('device', 'json');
        if (!dev) return json({ error: 'no device registered yet' }, 409);
        const cmd = await buildCommand(env, c);
        const stored = { seq: cmd.seq, payload: cmd.payload, sig: cmd.sig };
        const ttl = Math.max(3600, Math.ceil((JSON.parse(cmd.payload).exp - Date.now()) / 1000) + 3600);
        await env.KV.put('cmd:' + String(cmd.seq).padStart(8, '0'), JSON.stringify(stored), { expirationTtl: ttl });
        const r = await sendFcm(env, dev.token, { p: cmd.payload, s: cmd.sig });
        return json({ seq: cmd.seq, fcm: r });
      }

      if (p === '/status' && req.method === 'GET') {
        const dev = await env.KV.get('device', 'json');
        const list = await env.KV.list({ prefix: 'evt:' });
        const keys = list.keys.slice(-30);
        const events = [];
        for (const k of keys) events.push(await env.KV.get(k.name, 'json'));
        return json({ device: dev ? { model: dev.model, registered_at: dev.at } : null, events });
      }
      return json({ error: 'not found' }, 404);
    } catch (e) {
      return json({ error: String(e.message || e) }, 500);
    }
  },
};
