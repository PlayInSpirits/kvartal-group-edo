import { createServer } from 'node:http';
import { createServer as createSecureServer } from 'node:https';
import { randomInt, randomUUID } from 'node:crypto';
import { hostname } from 'node:os';
import { isIP } from 'node:net';
import { readFile } from 'node:fs/promises';
import { createDocument, equal, hour, loadConfig, mac, maxPdfBytes, openStore, randomToken,
  RequestError, sha256, statusOf, summary, transaction } from './store.mjs';
import { staffService } from './staff.mjs';
import { deliver, deliveryTarget } from './delivery.mjs';
import { botEndpoint, handleBotUpdate } from './bots.mjs';
import { siteService } from './site.mjs';

const config = loadConfig(process.env);
const db = openStore(config.dataDir);
const fold = (value) => value.toLocaleLowerCase('ru-RU');
db.function('fold', { deterministic: true }, fold);
const staff = await staffService(db, config);
const publicFile = (name) => readFile(new URL(`./public/${name}`, import.meta.url));
const assets = {
  '/sign.css': ['text/css; charset=utf-8', await publicFile('sign.css')],
  '/sign.js': ['text/javascript; charset=utf-8', await publicFile('sign.js')],
  '/brand.jpg': ['image/jpeg', await readFile(new URL('../android/res/drawable-nodpi/brand.jpg', import.meta.url))]
};
const signPage = await publicFile('sign.html');
const metadata = 'id, owner, title, recipient, phone, sha256, agreement, created, token, challenge, invited, invited_by, expires, attempts, cancelled, signed, code_length, delivery_id, delivery_at, delivery_state, delivery_channel';
const documentStatus = `CASE
  WHEN signed IS NOT NULL THEN 'signed'
  WHEN cancelled IS NOT NULL THEN 'cancelled'
  WHEN invited IS NULL THEN 'draft'
  WHEN expires <= ? OR attempts >= 5 THEN 'expired'
  ELSE 'pending'
END`;

function send(res, status, contentType, data, extra = {}) {
  res.writeHead(status, { 'Content-Type': contentType, ...extra });
  res.end(data);
}

function json(res, data, status = 200) {
  send(res, status, 'application/json; charset=utf-8', JSON.stringify(data));
}

async function body(req, limit = 8192) {
  if (req.headers['content-type']?.split(';')[0] !== 'application/json') {
    throw new RequestError(415, 'Ожидается JSON.');
  }
  if (Number(req.headers['content-length']) > limit) throw new RequestError(413, 'Слишком большой запрос.');
  const chunks = [];
  let size = 0;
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

const website = await siteService({ send });

function findById(id, actor) {
  const doc = db.prepare(`SELECT ${metadata} FROM documents WHERE id = ?`).get(id);
  if (!doc || (actor.role !== 'admin' && doc.owner !== actor.phone)) {
    throw new RequestError(404, 'Документ не найден.');
  }
  return doc;
}

function publicDocument(token) {
  const doc = db.prepare(`SELECT ${metadata} FROM documents WHERE token = ?`).get(token);
  if (!doc || doc.cancelled || doc.expires <= Date.now() ||
      (config.hostedDemo && !doc.signed && doc.delivery_state !== 'accepted')) {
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

function newCode() {
  return String(randomInt(100_000_000)).padStart(8, '0');
}

function issueInvitation(id, actor) {
  return transaction(db, () => {
    const doc = findById(id, actor);
    if (doc.signed || doc.cancelled) throw new RequestError(409, 'Документ уже подписан или отозван.');
    const now = Date.now();
    if (Math.max(doc.invited || 0, doc.delivery_at || 0) > now - 15_000) {
      throw new RequestError(429, 'Подождите 15 секунд перед выпуском новой ссылки.');
    }
    const token = randomToken();
    const code = newCode();
    const expires = now + hour;
    db.prepare(`UPDATE documents SET token = ?, challenge = ?, invited = ?, invited_by = ?, expires = ?,
      attempts = 0, code_length = 8, delivery_id = NULL, delivery_state = NULL, delivery_channel = NULL WHERE id = ?`)
      .run(token, mac(config.secret, `otp:${token}:${code}`), now, actor.phone, expires, id);
    return { ...summary(findById(id, actor)), code, link: `${config.base}/s/${token}` };
  });
}

async function sendInvitation(id, actor, input) {
  const job = transaction(db, () => {
    const doc = findById(id, actor);
    if (doc.signed || doc.cancelled) throw new RequestError(409, 'Документ уже подписан или отозван.');
    const now = Date.now();
    if (Math.max(doc.invited || 0, doc.delivery_at || 0) > now - 15_000) {
      throw new RequestError(429, 'Подождите 15 секунд перед новой отправкой.');
    }
    const target = deliveryTarget(config, input.channel, doc.phone, db);
    if (!config.previewMode && !config.agreementConfigured) {
      throw new RequestError(503, 'На сервере ещё не подключены условия подписания.');
    }
    const deliveryId = randomUUID();
    const token = randomToken();
    const code = newCode();
    const link = `${config.base}/s/${token}`;
    const text = [
      input.includeTitle === true ? doc.title : '',
      `Код подписи: ${code}`,
      config.previewMode ? '' : `Подписать документ: ${link}`
    ].filter(Boolean).join('\n');
    db.prepare("UPDATE documents SET delivery_id = ?, delivery_at = ?, delivery_state = 'sending', delivery_channel = ? WHERE id = ?")
      .run(deliveryId, now, target.channel, id);
    return { doc, target, deliveryId, token, code, link, text, now };
  });
  try {
    await deliver(config, job.target, job.deliveryId, job.doc.phone, job.text);
  } catch (error) {
    db.prepare("UPDATE documents SET delivery_state = 'failed' WHERE id = ? AND delivery_id = ?")
      .run(id, job.deliveryId);
    throw error;
  }
  return transaction(db, () => {
    const updated = db.prepare(`UPDATE documents SET token = ?, challenge = ?, invited = ?, invited_by = ?,
      expires = ?, attempts = 0, code_length = 8, delivery_state = ?, agreement = ?
      WHERE id = ? AND delivery_id = ? AND signed IS NULL AND cancelled IS NULL`).run(
      job.token, mac(config.secret, `otp:${job.token}:${job.code}`), job.now, actor.phone,
      job.now + hour, job.target.preview ? 'preview' : 'accepted', config.agreement, id, job.deliveryId
    );
    if (!updated.changes) throw new RequestError(409, 'Документ изменился. Обновите карточку.');
    return { ...summary(findById(id, actor)),
      ...(job.target.preview && { preview: { text: job.text, link: job.link } }) };
  });
}

function sign(token, input) {
  if (input.consent !== true || typeof input.code !== 'string' || !/^(?:\d{6}|\d{8})$/.test(input.code)) {
    throw new RequestError(400, 'Примите соглашение и введите код из сообщения.');
  }
  const result = transaction(db, () => {
    const now = Date.now();
    const doc = publicDocument(token);
    if (statusOf(doc, now) !== 'pending') throw new RequestError(409, 'Ссылка уже использована или недействительна.');
    if (doc.delivery_state === 'sending' && doc.delivery_at > now - 15_000) {
      throw new RequestError(409, 'Идёт отправка сообщения. Повторите через несколько секунд.');
    }
    if (input.code.length !== doc.code_length) throw new RequestError(400, 'Проверьте количество цифр в коде.');
    const digest = mac(config.secret, `otp:${token}:${input.code}`);
    if (!equal(digest, doc.challenge)) {
      db.prepare('UPDATE documents SET attempts = attempts + 1 WHERE id = ?').run(doc.id);
      return { error: doc.attempts === 4 ? 'Попытки закончились. Попросите сотрудника прислать новую ссылку.' : 'Неверный код.' };
    }
    const record = {
      version: 1, mode: config.previewMode ? 'demo' : 'production', method: 'MESSENGER_OTP',
      documentId: doc.id, title: doc.title, documentSha256: doc.sha256,
      recipient: doc.recipient, phone: doc.phone,
      identityDeclaration: { employeePhone: doc.owner, declaredAt: new Date(doc.created).toISOString() },
      preparedBy: doc.invited_by, agreement: doc.agreement,
      agreementSha256: sha256(doc.agreement), consent: true,
      codeIssuedAt: new Date(doc.invited).toISOString(), signedAt: new Date(now).toISOString(),
      ...(doc.delivery_channel && { deliveryChannel: doc.delivery_channel, deliveryStatus: doc.delivery_state })
    };
    const evidence = JSON.stringify({
      record, serverHmacSha256: mac(config.secret, `evidence:${JSON.stringify(record)}`)
    }, null, 2);
    db.prepare('UPDATE documents SET signed = ?, evidence = ?, challenge = NULL WHERE id = ?').run(now, evidence, doc.id);
    return { signedAt: record.signedAt };
  });
  if (result.error) throw new RequestError(400, result.error);
  return result;
}

async function staffRoute(req, res, url) {
  if (config.demo && !req.socket.encrypted) throw new RequestError(404, 'Страница не найдена.');
  const { pathname, searchParams } = url;
  const auth = pathname.match(/^\/api\/auth\/(account|login|register|device-request|device-status)$/);
  if (auth && req.method === 'POST') {
    const forwarded = req.headers['x-real-ip'];
    const address = config.hostedDemo && req.socket.remoteAddress === '127.0.0.1' &&
      typeof forwarded === 'string' && isIP(forwarded) ? forwarded : req.socket.remoteAddress || 'unknown';
    return json(res, await staff.publicRequest(auth[1], await body(req), address));
  }
  const actor = staff.actor(req);
  if (pathname === '/api/session' && req.method === 'GET') return json(res, { phone: actor.phone, role: actor.role, fullName: actor.fullName });
  if (pathname === '/api/session/logout' && req.method === 'POST') return json(res, staff.logout(actor));
  if (pathname === '/api/staff/invite' && req.method === 'POST') return json(res, staff.invite(actor, await body(req)), 201);
  if (pathname === '/api/staff/invitations' && req.method === 'GET') return json(res, staff.invitations(actor));
  const revoke = pathname.match(/^\/api\/staff\/invitations\/([a-f0-9]{64})\/revoke$/);
  if (revoke && req.method === 'POST') return json(res, staff.revokeInvitation(actor, revoke[1]));
  const decision = pathname.match(/^\/api\/staff\/device-requests\/([a-f0-9]{64})\/(approved|denied)$/);
  if (decision && req.method === 'POST') return json(res, staff.decideDevice(actor, decision[1], decision[2]));
  if (pathname === '/api/staff' && req.method === 'GET') {
    if (actor.role !== 'admin') throw new RequestError(403, 'Список команды доступен администратору.');
    const members = db.prepare(`SELECT phone, email, role, created, full_name AS fullName FROM staff
      ORDER BY CASE role WHEN 'admin' THEN 0 ELSE 1 END, created DESC`).all();
    const activeInvitations = db.prepare('SELECT COUNT(*) AS count FROM invitations WHERE used IS NULL AND expires > ?')
      .get(Date.now()).count;
    return json(res, { members, activeInvitations, deviceRequests: staff.deviceRequests(actor) });
  }
  if (pathname === '/api/clients' && req.method === 'GET') {
    const scoped = actor.role === 'admin' ? '' : 'WHERE owner = ?';
    const params = actor.role === 'admin' ? [] : [actor.phone];
    const before = searchParams.get('before');
    const cursor = before ? findById(before, actor) : null;
    const conditions = ['recency = 1'];
    if (cursor) {
      conditions.push('(created, id) < (?, ?)');
      params.push(cursor.created, cursor.id);
    }
    const result = db.prepare(`WITH contacts AS (
      SELECT id, phone, recipient, created,
        ROW_NUMBER() OVER (PARTITION BY phone ORDER BY created DESC, id DESC) AS recency,
        COUNT(*) OVER (PARTITION BY phone) AS documents
      FROM documents ${scoped}
    ) SELECT id, phone, recipient, created, documents FROM contacts
      WHERE ${conditions.join(' AND ')} ORDER BY created DESC, id DESC LIMIT 51`).all(...params);
    return json(res, { clients: result.slice(0, 50), next: result.length > 50 ? result[49].id : null });
  }
  if (pathname === '/api/documents' && req.method === 'GET') {
    const params = [Date.now()];
    const conditions = [];
    if (actor.role !== 'admin') {
      conditions.push('owner = ?');
      params.push(actor.phone);
    }
    const phone = searchParams.get('phone');
    if (phone) {
      if (!/^\+7\d{10}$/.test(phone)) throw new RequestError(400, 'Проверьте номер клиента.');
      conditions.push('phone = ?');
      params.push(phone);
    }
    const search = fold((searchParams.get('q') ?? '').trim().slice(0, 120));
    if (search) {
      const number = /^[+0-9 ()-]+$/.test(search) ? search.replace(/[^0-9]/g, '') : '';
      conditions.push('(INSTR(fold(title), ?) > 0 OR INSTR(fold(recipient), ?) > 0 OR (? <> \'\' AND INSTR(phone, ?) > 0))');
      params.push(search, search, number, number);
    }
    const status = searchParams.get('status') || 'all';
    if (!['all', 'draft', 'pending', 'signed', 'expired', 'cancelled'].includes(status)) {
      throw new RequestError(400, 'Неизвестный статус документа.');
    }
    const filter = conditions.length ? 'WHERE ' + conditions.join(' AND ') : '';
    const visible = `WITH visible AS (
      SELECT ${metadata}, ${documentStatus} AS document_status FROM documents ${filter}
    )`;
    const counts = Object.fromEntries(db.prepare(`${visible}
      SELECT document_status AS status, COUNT(*) AS count FROM visible GROUP BY document_status`)
      .all(...params).map(({ status: key, count }) => [key, count]));
    counts.all = Object.values(counts).reduce((total, count) => total + count, 0);
    const pageConditions = [];
    if (status !== 'all') {
      pageConditions.push('document_status = ?');
      params.push(status);
    }
    const before = searchParams.get('before');
    if (before) {
      const cursor = findById(before, actor);
      pageConditions.push('(created, id) < (?, ?)');
      params.push(cursor.created, cursor.id);
    }
    const pageFilter = pageConditions.length ? 'WHERE ' + pageConditions.join(' AND ') : '';
    const rows = db.prepare(`${visible} SELECT * FROM visible ${pageFilter} ORDER BY created DESC, id DESC LIMIT 51`).all(...params);
    return json(res, { mode: config.previewMode ? 'demo' : 'production', counts,
      next: rows.length > 50 ? rows[49].id : null, documents: rows.slice(0, 50).map(summary) });
  }
  if (pathname === '/api/documents' && req.method === 'POST') {
    return json(res, createDocument(db, config, actor, await body(req, Math.ceil(maxPdfBytes / 3) * 4 + 8192)), 201);
  }
  const match = pathname.match(/^\/api\/documents\/([a-f\d-]{36})(?:\/(invite|send|cancel|pdf|evidence|test-link))?$/);
  if (!match) throw new RequestError(404, 'Запрос не найден.');
  const [, id, action] = match;
  if (action === 'invite' && req.method === 'POST' && config.previewMode) return json(res, issueInvitation(id, actor));
  if (action === 'send' && req.method === 'POST') return json(res, await sendInvitation(id, actor, await body(req)));
  if (action === 'cancel' && req.method === 'POST') {
    const updated = transaction(db, () => {
      const doc = findById(id, actor);
      if (doc.signed) throw new RequestError(409, 'Документ уже подписан.');
      if (!doc.cancelled) db.prepare('UPDATE documents SET cancelled = ?, challenge = NULL WHERE id = ?').run(Date.now(), id);
      return summary(findById(id, actor));
    });
    return json(res, updated);
  }
  if (req.method === 'GET') {
    const doc = findById(id, actor);
    if (action === 'test-link' && config.previewMode && statusOf(doc) === 'pending') {
      return json(res, { link: `${config.base}/s/${doc.token}` });
    }
    if (action === 'pdf') return pdf(res, doc, true);
    if (action === 'evidence' && doc.signed) {
      const { evidence } = db.prepare('SELECT evidence FROM documents WHERE id = ?').get(id);
      return send(res, 200, 'application/json; charset=utf-8', evidence, {
        'Content-Disposition': 'attachment; filename="signing-record.json"'
      });
    }
    if (!action) return json(res, summary(doc));
  }
  throw new RequestError(404, 'Запрос не найден.');
}

async function route(req, res) {
  const url = new URL(req.url, config.base);
  const { pathname } = url;
  if (pathname === '/health' && req.method === 'GET') return json(res, { ok: true });
  if (website(req, res, url)) return;
  if (pathname === '/server-status' && req.method === 'GET' && config.demo && config.bind === '127.0.0.1') {
    const escape = (value) => String(value).replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;');
    return send(res, 200, 'text/html; charset=utf-8', `<!doctype html>
      <html lang="ru"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
      <title>Состояние сервера · Kvartal Group ЭДО</title>
      <style>body{font:17px system-ui;background:#f5f3f6;color:#221725;margin:0;padding:2rem}main{max-width:38rem;margin:auto;background:white;padding:1.5rem 2rem;border-radius:1rem}dt{font-weight:600;margin-top:1em}dd{margin:.25em 0 0;overflow-wrap:anywhere}.state{color:#226843}</style>
      <main><h1>Состояние сервера</h1><p class="state">Kvartal Group ЭДО работает</p><dl>
      <dt>Имя машины</dt><dd>${escape(hostname())}</dd>
      <dt>Подключение</dt><dd>${config.hostedDemo ? 'HTTPS' : 'Закрытый доступ'}</dd>
      <dt>Адрес сайта подписания в настройках</dt><dd>${escape(config.base)}</dd>
      <dt>Адрес Android API на сервере</dt><dd>https://127.0.0.1:${config.staffPort}</dd>
      <dt>Публичный адрес приложения</dt><dd>${config.hostedDemo ? escape(config.base) : 'В этом режиме не настроен'}</dd>
      </dl></main></html>`, {
      'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'"
    });
  }
  const botRoute = pathname.match(/^\/bots\/(telegram|max)$/);
  if (botRoute && req.method === 'POST') {
    const channel = botRoute[1];
    const bot = botEndpoint(config, channel, req.headers);
    await handleBotUpdate(config, db, channel, bot, await body(req, 64 * 1024));
    return json(res, { ok: true });
  }
  if (pathname.startsWith('/api/')) return staffRoute(req, res, url);
  if (req.method === 'GET' && Object.hasOwn(assets, pathname)) return send(res, 200, ...assets[pathname]);
  const match = pathname.match(/^\/s\/([A-Za-z\d_-]{32})(?:\/(info|pdf|sign))?$/);
  if (!match) throw new RequestError(404, 'Страница не найдена.');
  const [, token, action] = match;
  if (req.method === 'GET') {
    if (!action) {
      return send(res, 200, 'text/html; charset=utf-8', signPage, {
        'Content-Security-Policy': "default-src 'none'; style-src 'self'; script-src 'self'; img-src 'self'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'"
      });
    }
    const doc = publicDocument(token);
    const status = statusOf(doc);
    if (action === 'pdf' && status === 'pending') return pdf(res, doc);
    if (action === 'info') {
      return json(res, { title: doc.title, status, agreement: doc.agreement, codeLength: doc.code_length,
        expires: doc.expires, signed: doc.signed });
    }
  }
  if (req.method === 'POST' && action === 'sign') {
    if (req.headers.origin && !config.signingOrigins.has(req.headers.origin)) {
      throw new RequestError(403, 'Недопустимый источник.');
    }
    return json(res, sign(token, await body(req)));
  }
  throw new RequestError(404, 'Запрос не найден.');
}

async function handle(req, res) {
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
}

const browser = createServer(handle);
const servers = [browser];
if (config.demo) {
  const android = createSecureServer(config.tls, handle);
  servers.push(android);
  android.listen(config.staffPort, config.bind, () => console.log(`Kvartal Group ЭДО · HTTPS · ${config.bind}:${config.staffPort}`));
}
browser.listen(config.port, config.bind, () => console.log(`Kvartal Group ЭДО · ${config.bind}:${config.port}`));
for (const signal of ['SIGINT', 'SIGTERM']) {
  process.once(signal, async () => {
    await Promise.all(servers.map((server) => new Promise((done) => server.close(done))));
    db.close();
  });
}
