import { randomBytes, createCipheriv, createDecipheriv } from 'node:crypto';
import { hour, mac, phoneNumber, randomToken, RequestError, sha256, transaction } from './store.mjs';

export async function staffService(db, config) {
  const admin = db.prepare("SELECT phone FROM staff WHERE role = 'admin'").get();
  if (admin && admin.phone !== config.admin) throw new Error('Номер администратора базы отличается от настройки.');
  if (!admin) {
    db.prepare("INSERT INTO staff (phone, role, created) VALUES (?, 'admin', ?)").run(config.admin, Date.now());
  }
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

  const sessionLifetime = 30 * 24 * hour;

  function startSession(number, account) {
    const token = randomToken(32);
    const now = Date.now();
    db.prepare('DELETE FROM sessions WHERE expires <= ?').run(now);
    db.prepare('INSERT INTO sessions VALUES (?, ?, ?)').run(sha256(token), number, now + sessionLifetime);
    return { token, ...account, phone: number };
  }

  async function publicRequest(action, input, address) {
    throttle(action, address, action === 'account' ? 30 : 8);
    const number = phone(input);
    if (action === 'account') return { activationRequired: true };
    if (action === 'login' || Object.hasOwn(input, 'password')) {
      throw new RequestError(426, 'Обновите приложение для входа по приглашению.');
    }
    const code = typeof input.code === 'string' ? input.code.trim() : '';
    const fullName = typeof input.fullName === 'string' ? input.fullName.trim().replace(/\s+/g, ' ') : '';
    if (!/^[A-Za-z0-9_-]{22}$/.test(code)) {
      throw new RequestError(400, 'Проверьте код от администратора.');
    }
    if (fullName.length < 3 || fullName.length > 120 || !/^\p{L}[\p{L} .’'-]+$/u.test(fullName)) {
      throw new RequestError(400, 'Укажите ФИО сотрудника.');
    }
    const digest = mac(config.secret, 'staff:' + code);
    return transaction(db, () => {
      const now = Date.now();
      const account = db.prepare('SELECT role, full_name AS fullName FROM staff WHERE phone = ?').get(number);
      const invite = db.prepare('SELECT phone FROM invitations WHERE digest = ? AND expires > ? AND used IS NULL')
        .get(digest, now);
      if (!invite || (invite.phone !== number && (invite.phone || account))) {
        throw new RequestError(403, 'Код недействителен для этого номера, истёк или уже использован.');
      }
      db.prepare('DELETE FROM invitations WHERE digest = ?').run(digest);
      if (!account) {
        db.prepare("INSERT INTO staff (phone, role, created, full_name) VALUES (?, 'employee', ?, ?)")
          .run(number, now, fullName);
      } else if (!account.fullName) {
        db.prepare('UPDATE staff SET full_name = ? WHERE phone = ?').run(fullName, number);
      }
      return startSession(number, { role: account?.role || 'employee', fullName: account?.fullName || fullName });
    });
  }

  function actor(req) {
    const authorization = req.headers.authorization;
    if (!/^Bearer [A-Za-z0-9_-]{43}$/.test(authorization || '')) {
      throw new RequestError(401, 'Войдите в приложение.');
    }
    const digest = sha256(authorization.slice(7));
    const now = Date.now();
    const row = db.prepare(`SELECT st.phone, st.role, st.full_name AS fullName, se.expires FROM sessions se
      JOIN staff st ON st.phone = se.phone WHERE se.digest = ? AND se.expires > ?`).get(digest, now);
    if (!row) throw new RequestError(401, 'Срок сеанса истёк. Войдите снова.');
    if (row.expires < now + sessionLifetime - 24 * hour) {
      db.prepare('UPDATE sessions SET expires = ? WHERE digest = ?').run(now + sessionLifetime, digest);
    }
    return { ...row, digest };
  }

  function requireAdmin(user) {
    if (user.role !== 'admin') throw new RequestError(403, 'Коды создаёт администратор.');
  }

  function invite(user, input = {}) {
    requireAdmin(user);
    const number = input.phone == null || input.phone === '' ? null : phone(input);
    const code = randomToken(16);
    const now = Date.now();
    return transaction(db, () => {
      db.prepare('DELETE FROM invitations WHERE expires <= ? OR used IS NOT NULL').run(now);
      const count = db.prepare('SELECT COUNT(*) AS n FROM invitations WHERE used IS NULL').get().n;
      if (count >= 30) throw new RequestError(429, 'Слишком много действующих кодов.');
      const expires = now + 24 * hour;
      const digest = mac(config.secret, 'staff:' + code);
      db.prepare('INSERT INTO invitations (digest, created, expires, sealed_code, phone) VALUES (?, ?, ?, ?, ?)')
        .run(digest, now, expires, seal(code, digest), number);
      return { code, expires };
    });
  }

  function invitations(user) {
    requireAdmin(user);
    const rows = db.prepare('SELECT digest, created, expires, sealed_code, phone FROM invitations WHERE used IS NULL AND expires > ? ORDER BY created DESC')
      .all(Date.now());
    return { codes: rows.map((row) => ({
      id: row.digest, created: row.created, expires: row.expires, phone: row.phone, code: unseal(row.sealed_code, row.digest)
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
