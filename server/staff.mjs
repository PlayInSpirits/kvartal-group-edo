import { scrypt, randomBytes, createCipheriv, createDecipheriv } from 'node:crypto';
import { promisify } from 'node:util';
import { equal, hour, mac, phoneNumber, randomToken, RequestError, sha256, transaction } from './store.mjs';

const derive = promisify(scrypt);

async function passwordHash(password, salt = randomBytes(20).toString('base64url')) {
  const hash = await derive(password, salt, 48, { N: 32768, maxmem: 64 * 1024 * 1024 });
  return `${salt}.${hash.toString('base64url')}`;
}

async function matches(password, sealed) {
  return equal(await passwordHash(password, sealed.split('.')[0]), sealed);
}

export async function staffService(db, config) {
  const admin = db.prepare("SELECT phone, password FROM staff WHERE role = 'admin'").get();
  if (admin && admin.phone !== config.admin) throw new Error('Номер администратора базы отличается от настройки.');
  if (!admin) {
    db.prepare("INSERT INTO staff (phone, email, password, role, created) VALUES (?, NULL, ?, 'admin', ?)")
      .run(config.admin, await passwordHash(config.password), Date.now());
  } else if (!await matches(config.password, admin.password)) {
    const hash = await passwordHash(config.password);
    transaction(db, () => {
      db.prepare('UPDATE staff SET password = ? WHERE phone = ?').run(hash, config.admin);
      db.prepare('DELETE FROM sessions WHERE phone = ?').run(config.admin);
    });
  }
  const dummy = await passwordHash(randomToken());
  const counters = new Map();
  const invitationKey = Buffer.from(mac(config.secret, 'staff-invitation-encryption-v1'), 'hex');

  function seal(code, digest) {
    const nonce = randomBytes(12);
    const cipher = createCipheriv('aes-256-gcm', invitationKey, nonce);
    cipher.setAAD(Buffer.from(digest));
    const encrypted = Buffer.concat([cipher.update(code, 'utf8'), cipher.final()]);
    return Buffer.concat([nonce, cipher.getAuthTag(), encrypted]).toString('base64url');
  }

  function unseal(value, digest) {
    if (!value) return null;
    const buffer = Buffer.from(value, 'base64url');
    try {
      const decipher = createDecipheriv('aes-256-gcm', invitationKey, buffer.subarray(0, 12));
      decipher.setAAD(Buffer.from(digest));
      decipher.setAuthTag(buffer.subarray(12, 28));
      return Buffer.concat([decipher.update(buffer.subarray(28)), decipher.final()]).toString('utf8');
    } catch {
      return null;
    }
  }

  function throttle(action, address, limit) {
    const minute = Math.floor(Date.now() / 60_000);
    const globalKey = action + ':all';
    const localKey = action + ':' + address;
    for (const [key, val] of counters) if (val.minute < minute) counters.delete(key);
    const local = counters.get(localKey) || { minute, count: 0 };
    const global = counters.get(globalKey) || { minute, count: 0 };
    if (local.count >= limit || global.count >= limit * 6) {
      throw new RequestError(429, 'Слишком много запросов. Повторите через минуту.');
    }
    local.count++;
    global.count++;
    counters.set(localKey, local);
    counters.set(globalKey, global);
  }

  function phone(input) {
    const normalized = phoneNumber(input.phone);
    if (!normalized) throw new RequestError(400, 'Номер SIM должен начинаться с +7.');
    return normalized;
  }

  function startSession(number, role, remember) {
    const token = randomToken(32);
    const now = Date.now();
    db.prepare('DELETE FROM sessions WHERE expires <= ?').run(now);
    db.prepare('INSERT INTO sessions VALUES (?, ?, ?)').run(sha256(token), number,
      now + (remember === true ? 30 * 24 : 12) * hour);
    return { token, role, phone: number };
  }

  async function publicRequest(action, input, address) {
    throttle(action, address, action === 'account' ? 30 : 8);
    const number = phone(input);
    const account = db.prepare('SELECT role, password FROM staff WHERE phone = ?').get(number);
    if (action === 'account') return { registered: Boolean(account) };
    if (typeof input.password !== 'string' || input.password.length < 8 || input.password.length > 128) {
      throw new RequestError(400, 'Пароль должен содержать от 8 до 128 символов.');
    }
    if (action === 'login') {
      const valid = await matches(input.password, account?.password || dummy);
      if (!account || !valid) throw new RequestError(401, 'Неверный номер или пароль.');
      return startSession(number, account.role, input.remember);
    }
    const email = typeof input.email === 'string' ? input.email.trim() : '';
    const code = typeof input.code === 'string' ? input.code.trim() : '';
    const fullName = typeof input.fullName === 'string' ? input.fullName.trim().replace(/\s+/g, ' ') : '';
    if (account) throw new RequestError(409, 'Этот номер уже зарегистрирован. Войдите с паролем.');
    if (input.password !== input.confirmation || email.length > 254 ||
        !/^[^@\s]+@[^@\s.]+(?:\.[^@\s.]+)+$/.test(email) || !/^[A-Za-z0-9_-]{22}$/.test(code)) {
      throw new RequestError(400, 'Проверьте почту, повтор пароля и код от администратора.');
    }
    if (fullName.length < 3 || fullName.length > 120 || !/^\p{L}[\p{L} .’'-]+$/u.test(fullName)) {
      throw new RequestError(400, 'Укажите ФИО сотрудника.');
    }
    const digest = mac(config.secret, 'staff:' + code);
    const hash = await passwordHash(input.password);
    return transaction(db, () => {
      const now = Date.now();
      const invite = db.prepare('UPDATE invitations SET used = ?, sealed_code = NULL WHERE digest = ? AND expires > ? AND used IS NULL')
        .run(now, digest, now);
      if (!invite.changes) throw new RequestError(403, 'Код недействителен, истёк или уже использован.');
      if (db.prepare('SELECT 1 FROM staff WHERE phone = ?').get(number)) {
        throw new RequestError(409, 'Номер уже зарегистрирован.');
      }
      db.prepare("INSERT INTO staff (phone, email, password, role, created, full_name) VALUES (?, ?, ?, 'employee', ?, ?)")
        .run(number, email, hash, now, fullName);
      return startSession(number, 'employee', input.remember);
    });
  }

  function actor(req) {
    const authorization = req.headers.authorization;
    if (!/^Bearer [A-Za-z0-9_-]{43}$/.test(authorization || '')) {
      throw new RequestError(401, 'Войдите в приложение.');
    }
    const digest = sha256(authorization.slice(7));
    const row = db.prepare(`SELECT st.phone, st.role FROM sessions se
      JOIN staff st ON st.phone = se.phone WHERE se.digest = ? AND se.expires > ?`).get(digest, Date.now());
    if (!row) throw new RequestError(401, 'Срок сеанса истёк. Войдите снова.');
    return { ...row, digest };
  }

  function requireAdmin(user) {
    if (user.role !== 'admin') throw new RequestError(403, 'Коды создаёт администратор.');
  }

  function invite(user) {
    requireAdmin(user);
    const code = randomToken(16);
    const now = Date.now();
    return transaction(db, () => {
      db.prepare('DELETE FROM invitations WHERE expires <= ?').run(now);
      const count = db.prepare('SELECT COUNT(*) AS n FROM invitations WHERE used IS NULL').get().n;
      if (count >= 30) throw new RequestError(429, 'Слишком много действующих кодов.');
      const expires = now + 24 * hour;
      const digest = mac(config.secret, 'staff:' + code);
      db.prepare('INSERT INTO invitations (digest, created, expires, sealed_code) VALUES (?, ?, ?, ?)')
        .run(digest, now, expires, seal(code, digest));
      return { code, expires };
    });
  }

  function invitations(user) {
    requireAdmin(user);
    const rows = db.prepare('SELECT digest, created, expires, sealed_code FROM invitations WHERE used IS NULL AND expires > ? ORDER BY created DESC')
      .all(Date.now());
    return { codes: rows.map((row) => ({
      id: row.digest, created: row.created, expires: row.expires, code: unseal(row.sealed_code, row.digest)
    })) };
  }

  function revokeInvitation(user, id) {
    requireAdmin(user);
    const removed = db.prepare('DELETE FROM invitations WHERE digest = ? AND used IS NULL AND expires > ?')
      .run(id, Date.now());
    if (!removed.changes) throw new RequestError(404, 'Действующий код не найден.');
    return { ok: true };
  }

  function logout(user) {
    db.prepare('DELETE FROM sessions WHERE digest = ?').run(user.digest);
    return { ok: true };
  }

  return { publicRequest, actor, invite, invitations, revokeInvitation, logout };
}
