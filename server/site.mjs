import { createHash, randomUUID } from 'node:crypto';
import { isIP } from 'node:net';
import { readFile } from 'node:fs/promises';
import { equal, randomToken, sha256, RequestError, transaction } from './store.mjs';

const hour = 3_600_000;
const sessionAge = 7 * 24 * hour;
const tokenPattern = /^[A-Za-z0-9_-]{43}$/;
const visibleFields = 'id, name, text, created';
const secureCookie = (key, value, age) =>
  `${key}=${value}; Path=/; Max-Age=${age / 1000}; Secure; HttpOnly; SameSite=Lax`;

function cookie(req, name) {
  const value = req.headers.cookie?.split(';').map((item) => item.trim()).find((item) => item.startsWith(name + '='));
  return value?.slice(name.length + 1) || '';
}

function redirect(res, location, cookies = []) {
  res.writeHead(303, { Location: location, ...(cookies.length && { 'Set-Cookie': cookies }) });
  res.end();
}

async function jsonRequest(url, options) {
  try {
    const response = await fetch(url, { ...options, redirect: 'error', signal: AbortSignal.timeout(7000) });
    if (response.ok) return await response.json();
  } catch {
    // A temporary provider error should not disclose tokens or request details.
  }
  throw new RequestError(502, 'Сервис Яндекса временно недоступен.');
}

export async function siteService({ db, config, env, send, json, body }) {
  const origin = new URL(env.EDO_SITE_ORIGIN || config.base).origin;
  const secureSite = origin.startsWith('https://');
  const clientId = env.EDO_YANDEX_CLIENT_ID;
  const clientSecret = env.EDO_YANDEX_CLIENT_SECRET;
  const loginEnabled = Boolean(secureSite && clientId && clientSecret);
  const captchaKey = env.EDO_SMARTCAPTCHA_SITE_KEY;
  const captchaSecret = env.EDO_SMARTCAPTCHA_SECRET;
  const moderators = new Set((env.EDO_SITE_MODERATOR_YANDEX_IDS || '').split(',').map((id) => id.trim()).filter(Boolean));
  const callback = origin + '/site/auth/callback';
  const site = {
    '/': ['text/html; charset=utf-8', 'home.html'],
    '/site/home.css': ['text/css; charset=utf-8', 'home.css'],
    '/site/home.js': ['text/javascript; charset=utf-8', 'home.js'],
    '/site/kvartal-banner.png': ['image/png', 'kvartal-banner.png']
  };
  for (const asset of Object.values(site)) asset[1] = await readFile(new URL(`./public/${asset[1]}`, import.meta.url));
  const limits = new Map();
  db.exec(`
    CREATE TABLE IF NOT EXISTS site_logins (
      digest TEXT PRIMARY KEY, verifier TEXT NOT NULL, expires INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS site_sessions (
      digest TEXT PRIMARY KEY, subject TEXT NOT NULL, name TEXT NOT NULL, expires INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS site_comments (
      id TEXT PRIMARY KEY, subject TEXT NOT NULL, name TEXT NOT NULL, text TEXT NOT NULL,
      created INTEGER NOT NULL, state TEXT NOT NULL CHECK(state IN ('pending', 'approved', 'rejected'))
    );
    CREATE INDEX IF NOT EXISTS site_comments_state ON site_comments(state, created);
    CREATE INDEX IF NOT EXISTS site_comments_author ON site_comments(subject, created);
  `);

  function clientAddress(req) {
    const realIp = req.headers['x-real-ip'];
    if ((config.hostedDemo || !config.demo) && req.socket.remoteAddress === '127.0.0.1' &&
        typeof realIp === 'string' && isIP(realIp)) return realIp;
    return req.socket.remoteAddress || 'unknown';
  }

  function rate(key, windowMs, max) {
    const now = Date.now();
    let entry = limits.get(key);
    if (!entry || entry.until <= now) {
      if (limits.size >= 5000) {
        for (const [id, item] of limits) if (item.until <= now) limits.delete(id);
        if (limits.size >= 5000) throw new RequestError(429, 'Слишком много запросов. Попробуйте позднее.');
      }
      entry = { until: now + windowMs, count: 0 };
      limits.set(key, entry);
    }
    if (++entry.count > max) throw new RequestError(429, 'Слишком много запросов. Попробуйте позднее.');
    return entry.count;
  }

  function activeSession(req) {
    const token = cookie(req, '__Host-kg-session');
    return tokenPattern.test(token) && db.prepare(
      'SELECT subject, name FROM site_sessions WHERE digest = ? AND expires > ?'
    ).get(sha256(token), Date.now());
  }

  function requireOrigin(req) {
    if (req.headers.origin !== origin) throw new RequestError(403, 'Откройте сайт по основному адресу.');
  }

  async function oauthCallback(req, res, query) {
    const state = query.get('state') || '';
    const expected = cookie(req, '__Host-kg-oauth');
    const clear = secureCookie('__Host-kg-oauth', '', 0);
    if (!tokenPattern.test(state) || !equal(state, expected)) return redirect(res, '/?login=failed#comments', [clear]);
    const request = db.prepare('DELETE FROM site_logins WHERE digest = ? AND expires > ? RETURNING verifier')
      .get(sha256(state), Date.now());
    const code = query.get('code') || '';
    if (!request || !code || code.length > 512) return redirect(res, '/?login=failed#comments', [clear]);
    try {
      const token = await jsonRequest('https://oauth.yandex.ru/token', {
        method: 'POST', body: new URLSearchParams({
          grant_type: 'authorization_code', code, client_id: clientId, client_secret: clientSecret,
          code_verifier: request.verifier
        })
      });
      if (typeof token.access_token !== 'string' || !token.access_token) throw new Error('missing access token');
      const user = await jsonRequest('https://login.yandex.ru/info?format=json',
        { headers: { Authorization: 'OAuth ' + token.access_token } });
      if (user.client_id !== clientId || typeof user.id !== 'string' || !/^\d{1,32}$/.test(user.id)) throw new Error('invalid account');
      const name = String(user.display_name || user.first_name || 'Пользователь Яндекса')
        .replace(/[\u0000-\u001f\u007f]/g, '').trim().slice(0, 70).toWellFormed() || 'Пользователь Яндекса';
      const session = randomToken(32);
      const old = cookie(req, '__Host-kg-session');
      transaction(db, () => {
        db.prepare('DELETE FROM site_sessions WHERE expires <= ? OR digest = ?').run(Date.now(), sha256(old));
        db.prepare('INSERT INTO site_sessions VALUES (?, ?, ?, ?)').run(sha256(session), user.id, name, Date.now() + sessionAge);
      });
      return redirect(res, '/#comments', [clear, secureCookie('__Host-kg-session', session, sessionAge)]);
    } catch {
      return redirect(res, '/?login=failed#comments', [clear]);
    }
  }

  async function submit(req, res, user, address) {
    if (!user) throw new RequestError(401, 'Чтобы оставить комментарий, войдите через Яндекс.');
    const attempts = rate('comment-ip:' + address, 10 * 60_000, 16);
    rate('comment-user:' + user.subject, 10 * 60_000, 8);
    const input = await body(req, 8192);
    const text = typeof input.text === 'string' ? input.text.trim() : '';
    if (text.length < 3 || text.length > 1500 || /[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/.test(text)) {
      throw new RequestError(400, 'Комментарий должен содержать от 3 до 1500 символов.');
    }
    if (attempts > 3) {
      if (!captchaKey || !captchaSecret) throw new RequestError(429, 'Попробуйте отправить комментарий позднее.');
      if (typeof input.captcha !== 'string' || !input.captcha || input.captcha.length > 4096) {
        return json(res, { captchaKey }, 428);
      }
      const check = await jsonRequest('https://smartcaptcha.cloud.yandex.ru/validate', {
        method: 'POST', body: new URLSearchParams({ secret: captchaSecret, token: input.captcha, ip: address })
      });
      if (check.status !== 'ok' || check.host !== new URL(origin).host) {
        throw new RequestError(403, 'Проверка не пройдена. Попробуйте ещё раз.');
      }
    }
    transaction(db, () => {
      const recent = db.prepare('SELECT count(*) AS count FROM site_comments WHERE subject = ? AND created > ?')
        .get(user.subject, Date.now() - hour);
      if (recent.count >= 5) throw new RequestError(429, 'Пока можно отправить до пяти комментариев в час.');
      db.prepare("INSERT INTO site_comments VALUES (?, ?, ?, ?, ?, 'pending')")
        .run(randomUUID(), user.subject, user.name, text, Date.now());
    });
    return json(res, { pending: true }, 201);
  }

  return async function routeSite(req, res, url) {
    const { pathname, searchParams } = url;
    if (req.method === 'GET' && Object.hasOwn(site, pathname)) {
      const headers = pathname === '/' ? {
        'Content-Security-Policy': "default-src 'none'; script-src 'self' https://smartcaptcha.cloud.yandex.ru; connect-src 'self' https://smartcaptcha.cloud.yandex.ru; style-src 'self' 'unsafe-inline'; img-src 'self'; frame-src https://smartcaptcha.cloud.yandex.ru; form-action 'self'; base-uri 'none'; frame-ancestors 'none'"
      } : { 'Cache-Control': 'public, max-age=600' };
      send(res, 200, ...site[pathname], headers);
      return;
    }
    if (!pathname.startsWith('/site/')) return false;
    if (req.method === 'GET' && pathname === '/site/state') {
      const user = loginEnabled && activeSession(req);
      const comments = db.prepare(`SELECT ${visibleFields} FROM site_comments WHERE state='approved' ORDER BY created DESC LIMIT 50`).all();
      return json(res, { comments, user: user ? { name: user.name, moderator: moderators.has(user.subject) } : null,
        loginUrl: loginEnabled ? origin + '/site/auth/login' : null });
    }
    const address = clientAddress(req);
    if (req.method === 'GET' && ['/site/auth/login', '/site/auth/callback'].includes(pathname)) {
      if (!loginEnabled) throw new RequestError(503, 'Вход через Яндекс ещё не настроен.');
      if (req.headers.host !== new URL(origin).host) throw new RequestError(400, 'Откройте основной адрес сайта.');
      rate('oauth:' + address, 10 * 60_000, 25);
      if (pathname.endsWith('/callback')) return oauthCallback(req, res, searchParams);
      const state = randomToken(32);
      const verifier = randomToken(32);
      db.prepare('DELETE FROM site_logins WHERE expires <= ?').run(Date.now());
      db.prepare('INSERT INTO site_logins VALUES (?, ?, ?)').run(sha256(state), verifier, Date.now() + 600_000);
      const target = new URL('https://oauth.yandex.ru/authorize');
      target.search = new URLSearchParams({
        response_type: 'code', client_id: clientId, redirect_uri: callback, scope: 'login:info', state,
        code_challenge_method: 'S256', code_challenge: createHash('sha256').update(verifier).digest('base64url')
      });
      return redirect(res, target.href, [secureCookie('__Host-kg-oauth', state, 600_000)]);
    }
    if (!loginEnabled) throw new RequestError(503, 'Комментарии пока открыты только для чтения.');
    const user = activeSession(req);
    if (req.method === 'POST') {
      requireOrigin(req);
      if (pathname === '/site/auth/logout') {
        db.prepare('DELETE FROM site_sessions WHERE digest = ?').run(sha256(cookie(req, '__Host-kg-session')));
        res.setHeader('Set-Cookie', secureCookie('__Host-kg-session', '', 0));
        return json(res, { ok: true });
      }
      if (pathname === '/site/comments') return submit(req, res, user, address);
    }
    if (pathname === '/site/moderation') {
      if (!user || !moderators.has(user.subject)) throw new RequestError(403, 'Раздел доступен модератору.');
      if (req.method === 'GET') return json(res, { comments: db.prepare(
        `SELECT ${visibleFields} FROM site_comments WHERE state='pending' ORDER BY created LIMIT 50`
      ).all() });
      if (req.method === 'POST') {
        const { id, decision } = await body(req, 1024);
        if (typeof id !== 'string' || !['approved', 'rejected'].includes(decision)) {
          throw new RequestError(400, 'Укажите решение по комментарию.');
        }
        const change = db.prepare("UPDATE site_comments SET state=? WHERE id=? AND state='pending'").run(decision, id);
        if (!change.changes) throw new RequestError(404, 'Комментарий уже обработан.');
        return json(res, { ok: true });
      }
    }
    throw new RequestError(404, 'Страница не найдена.');
  };
}
