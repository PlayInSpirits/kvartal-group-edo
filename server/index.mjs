import { createServer } from 'node:http';
import { randomBytes, randomInt } from 'node:crypto';
import { appendFile, readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import {
  codeMs, createDocument, equal, loadConfig, mac, maxPdfBytes, openStore,
  RequestError, reserveSms, resendMs, sha256, statusOf, summary, transaction
} from './store.mjs';

const config = loadConfig(process.env);
const db = openStore(config.dataDir);
const publicFile = (name) => readFile(new URL(`./public/${name}`, import.meta.url));
const assets = {
  '/sign.css': ['text/css; charset=utf-8', await publicFile('sign.css')],
  '/sign.js': ['text/javascript; charset=utf-8', await publicFile('sign.js')],
  '/brand.jpg': ['image/jpeg', await readFile(new URL('../android/res/drawable-nodpi/brand.jpg', import.meta.url))]
};
const signPage = await publicFile('sign.html');
const metadata = 'id, token, title, recipient, phone, sha256, agreement, created, expires, signed, cancelled, invitation_state, invitation_at';

function send(res, status, contentType, data, extra = {}) {
  res.writeHead(status, { 'Content-Type': contentType, ...extra });
  res.end(data);
}

function json(res, data, status = 200) {
  send(res, status, 'application/json; charset=utf-8', JSON.stringify(data));
}

async function body(req, limit = 4096) {
  if (req.headers['content-type']?.split(';')[0] !== 'application/json') {
    throw new RequestError(415, 'Ожидается JSON.');
  }
  if (Number(req.headers['content-length']) > limit) {
    throw new RequestError(413, 'Слишком большой запрос.');
  }
  const chunks = [];
  let size = 0;
  // Leave the socket writable so oversized requests can receive a JSON response.
  for await (const part of req.iterator({ destroyOnReturn: false })) {
    size += part.length;
    if (size > limit) {
      req.resume();
      throw new RequestError(413, 'Слишком большой запрос.');
    }
    chunks.push(part);
  }
  try {
    const value = JSON.parse(Buffer.concat(chunks).toString('utf8'));
    if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error();
    return value;
  } catch {
    throw new RequestError(400, 'Некорректный запрос.');
  }
}

async function sendSms(doc, kind, message) {
  if (config.demo) {
    const id = randomBytes(10).toString('hex');
    await appendFile(resolve(config.dataDir, 'demo-sms.jsonl'), JSON.stringify({
      id, kind, to: doc.phone, documentId: doc.id, message
    }) + '\n', { mode: 0o600 });
    return id;
  }
  const phone = doc.phone.slice(1);
  const fields = new URLSearchParams({ api_id: config.smsApiId, to: phone, msg: message, json: '1' });
  if (config.smsSender) fields.set('from', config.smsSender);
  let result;
  try {
    const response = await fetch('https://sms.ru/sms/send', {
      method: 'POST', body: fields, redirect: 'error', signal: AbortSignal.timeout(12_000)
    });
    if (response.ok) result = (await response.json()).sms?.[phone];
  } catch {
    throw new RequestError(502, 'Ответ от СМС-сервиса не получен. Повторите позже.');
  }
  if (result?.status_code !== 100 || typeof result.sms_id !== 'string') {
    throw new RequestError(502, 'СМС-сервис не принял сообщение.');
  }
  return result.sms_id;
}

function active(doc, now = Date.now()) {
  if (statusOf(doc, now) !== 'pending') {
    throw new RequestError(409, 'Документ уже подписан, отозван или ссылка истекла.');
  }
}

function findById(id) {
  const doc = db.prepare(`SELECT ${metadata} FROM documents WHERE id = ?`).get(id);
  if (!doc) throw new RequestError(404, 'Документ не найден.');
  return doc;
}

function publicDocument(token) {
  const doc = db.prepare(`SELECT ${metadata} FROM documents WHERE token = ?`).get(token);
  if (!doc || doc.cancelled || doc.expires <= Date.now()) {
    throw new RequestError(404, 'Ссылка недоступна или срок её действия истёк.');
  }
  return doc;
}

function pdf(res, doc, download = false) {
  const { pdf: bytes } = db.prepare('SELECT pdf FROM documents WHERE id = ?').get(doc.id);
  const filename = encodeURIComponent(doc.title).replace(/['()]/g, (char) => '%' + char.charCodeAt(0).toString(16));
  send(res, 200, 'application/pdf', bytes, {
    'Content-Length': bytes.length,
    'Content-Disposition': `${download ? 'attachment' : 'inline'}; filename="document.pdf"; filename*=UTF-8''${filename}.pdf`
  });
}

async function invite(id) {
  const now = Date.now();
  const doc = transaction(db, () => {
    const current = findById(id);
    active(current, now);
    if (current.invitation_state === 'accepted') return null;
    reserveSms(db, current, 'invitation', now);
    db.prepare("UPDATE documents SET invitation_state = 'sending', invitation_at = ? WHERE id = ?").run(now, id);
    return current;
  });
  if (!doc) return summary(findById(id), config);
  try {
    await sendSms(doc, 'invitation', `Kvartal Group ЭДО. Документ на подпись: ${config.base}/s/${doc.token}`);
    db.prepare("UPDATE documents SET invitation_state = 'accepted' WHERE id = ? AND invitation_at = ?").run(id, now);
  } catch (error) {
    db.prepare("UPDATE documents SET invitation_state = 'failed' WHERE id = ? AND invitation_at = ?").run(id, now);
    throw error;
  }
  return summary(findById(id), config);
}

async function issueCode(token) {
  const now = Date.now();
  const code = String(randomInt(1_000_000)).padStart(6, '0');
  const challenge = randomBytes(18).toString('base64url');
  const doc = transaction(db, () => {
    const current = publicDocument(token);
    active(current, now);
    reserveSms(db, current, 'code', now);
    db.prepare(`INSERT INTO codes (document_id, challenge, digest, expires)
      VALUES (?, ?, ?, ?) ON CONFLICT(document_id) DO UPDATE SET
      challenge = excluded.challenge, digest = excluded.digest, expires = excluded.expires, attempts = 0, sent = 0`)
      .run(current.id, challenge, mac(config.secret, `otp:${challenge}:${code}`), now + codeMs);
    return current;
  });
  try {
    await sendSms(doc, 'code', `Код подписи Kvartal Group ЭДО: ${code}. Действует 5 минут. Никому не сообщайте код.`);
    const updated = db.prepare('UPDATE codes SET sent = 1 WHERE document_id = ? AND challenge = ?').run(doc.id, challenge);
    if (!updated.changes) throw new RequestError(409, 'Документ больше не доступен для подписания.');
    return { resendAfterSeconds: resendMs / 1000 };
  } catch (error) {
    db.prepare('DELETE FROM codes WHERE document_id = ? AND challenge = ?').run(doc.id, challenge);
    throw error;
  }
}

function sign(token, input) {
  if (input.consent !== true || typeof input.code !== 'string' || !/^\d{6}$/.test(input.code)) {
    throw new RequestError(400, 'Примите соглашение и введите шестизначный код.');
  }
  const now = Date.now();
  const result = transaction(db, () => {
    const doc = publicDocument(token);
    active(doc, now);
    const otp = db.prepare('SELECT * FROM codes WHERE document_id = ?').get(doc.id);
    if (!otp?.sent || otp.expires <= now || otp.attempts >= 5) {
      throw new RequestError(409, 'Запросите новый код.');
    }
    const digest = mac(config.secret, `otp:${otp.challenge}:${input.code}`);
    if (!equal(digest, otp.digest)) {
      db.prepare('UPDATE codes SET attempts = attempts + 1 WHERE document_id = ?').run(doc.id);
      return { error: otp.attempts === 4 ? 'Попытки закончились. Запросите новый код.' : 'Неверный код.' };
    }
    const record = {
      version: 1, mode: config.demo ? 'demo' : 'production', method: 'SMS_OTP',
      documentId: doc.id, title: doc.title, documentSha256: doc.sha256,
      recipient: doc.recipient, phone: doc.phone, agreement: doc.agreement,
      agreementSha256: sha256(doc.agreement), consent: true,
      codeIssuedAt: new Date(otp.expires - codeMs).toISOString(), signedAt: new Date(now).toISOString()
    };
    const evidence = JSON.stringify({
      record, serverHmacSha256: mac(config.secret, `evidence:${JSON.stringify(record)}`)
    }, null, 2);
    db.prepare('UPDATE documents SET signed = ?, evidence = ? WHERE id = ?').run(now, evidence, doc.id);
    db.prepare('DELETE FROM codes WHERE document_id = ?').run(doc.id);
    return { signedAt: record.signedAt };
  });
  if (result.error) throw new RequestError(400, result.error);
  return result;
}

async function adminRoute(req, res, url) {
  if (!equal(req.headers.authorization || '', `Bearer ${config.admin}`)) {
    throw new RequestError(401, 'Проверьте ключ доступа.');
  }
  const { pathname, searchParams } = url;
  if (pathname === '/api/documents' && req.method === 'GET') {
    const before = searchParams.get('before');
    const cursor = before ? findById(before) : null;
    const list = db.prepare(cursor
      ? `SELECT ${metadata} FROM documents WHERE (created, id) < (?, ?) ORDER BY created DESC, id DESC LIMIT 51`
      : `SELECT ${metadata} FROM documents ORDER BY created DESC, id DESC LIMIT 51`);
    const rows = cursor ? list.all(cursor.created, cursor.id) : list.all();
    return json(res, { mode: config.demo ? 'demo' : 'production',
      next: rows.length > 50 ? rows[49].id : null, documents: rows.slice(0, 50).map((doc) => summary(doc, config)) });
  }
  if (pathname === '/api/documents' && req.method === 'POST') {
    return json(res, createDocument(db, config, await body(req, Math.ceil(maxPdfBytes / 3) * 4 + 4096)), 201);
  }
  const match = pathname.match(/^\/api\/documents\/([a-f\d-]{36})(?:\/(invite|cancel|pdf|evidence))?$/);
  if (!match) throw new RequestError(404, 'Запрос не найден.');
  const [, id, action] = match;
  if (action === 'invite' && req.method === 'POST') return json(res, await invite(id));
  if (action === 'cancel' && req.method === 'POST') {
    const updated = transaction(db, () => {
      const doc = findById(id);
      if (!doc.cancelled) {
        active(doc);
        db.prepare('UPDATE documents SET cancelled = ? WHERE id = ?').run(Date.now(), id);
        db.prepare('DELETE FROM codes WHERE document_id = ?').run(id);
      }
      return summary(findById(id), config);
    });
    return json(res, updated);
  }
  if (req.method === 'GET') {
    const doc = findById(id);
    if (action === 'pdf') return pdf(res, doc, true);
    if (action === 'evidence' && doc.signed) {
      const { evidence } = db.prepare('SELECT evidence FROM documents WHERE id = ?').get(id);
      return send(res, 200, 'application/json; charset=utf-8', evidence, {
        'Content-Disposition': 'attachment; filename="signing-record.json"'
      });
    }
    if (!action) return json(res, summary(doc, config));
  }
  throw new RequestError(404, 'Запрос не найден.');
}

async function route(req, res) {
  const { pathname } = new URL(req.url, config.base);
  if (pathname === '/health' && req.method === 'GET') return json(res, { ok: true });
  if (pathname.startsWith('/api/')) return adminRoute(req, res, new URL(req.url, config.base));
  if (req.method === 'GET' && Object.hasOwn(assets, pathname)) return send(res, 200, ...assets[pathname]);
  const match = pathname.match(/^\/s\/([A-Za-z\d_-]{32})(?:\/(info|pdf|code|sign))?$/);
  if (!match) throw new RequestError(404, 'Страница не найдена.');
  const [, token, action] = match;
  if (req.method === 'GET') {
    if (!action) {
      return send(res, 200, 'text/html; charset=utf-8', signPage, {
        'Content-Security-Policy': "default-src 'none'; style-src 'self'; script-src 'self'; img-src 'self'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'"
      });
    }
    const doc = publicDocument(token);
    if (action === 'pdf') return pdf(res, doc);
    if (action === 'info') {
      return json(res, { demo: config.demo, title: doc.title, phone: '••• ' + doc.phone.slice(-4),
        agreement: doc.agreement, sha256: doc.sha256, expires: doc.expires, signed: doc.signed });
    }
  }
  if (req.method === 'POST' && (action === 'code' || action === 'sign')) {
    if (req.headers.origin && req.headers.origin !== config.base) throw new RequestError(403, 'Недопустимый источник.');
    const input = await body(req);
    return json(res, action === 'code' ? await issueCode(token) : sign(token, input));
  }
  throw new RequestError(404, 'Запрос не найден.');
}

const server = createServer(async (req, res) => {
  res.setHeader('Cache-Control', 'no-store');
  res.setHeader('Referrer-Policy', 'no-referrer');
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.setHeader('X-Frame-Options', 'DENY');
  try {
    await route(req, res);
  } catch (error) {
    if (res.headersSent || res.destroyed) return;
    if (error instanceof RequestError) return json(res, { error: error.message }, error.status);
    console.error('Ошибка сервера:', error.code || error.name);
    json(res, { error: 'Внутренняя ошибка сервера.' }, 500);
  }
});
server.listen(config.port, config.bind, () => console.log(`Kvartal Group ЭДО · ${config.demo ? 'demo' : 'production'} · ${config.bind}:${config.port}`));
for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => server.close(() => db.close()));
}
