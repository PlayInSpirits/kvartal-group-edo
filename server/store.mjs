import { DatabaseSync } from 'node:sqlite';
import { createHash, createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import { mkdirSync, readFileSync } from 'node:fs';
import { resolve } from 'node:path';

export const maxPdfBytes = 10 * 1024 * 1024;
export const hour = 60 * 60 * 1000;
export const sha256 = (value) => createHash('sha256').update(value).digest('hex');
export const mac = (key, value) => createHmac('sha256', key).update(value).digest('hex');
export const equal = (a, b) => timingSafeEqual(Buffer.from(sha256(a), 'hex'), Buffer.from(sha256(b), 'hex'));
export const randomToken = (length = 24) => randomBytes(length).toString('base64url');

export class RequestError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

export function phoneNumber(value) {
  const digits = typeof value === 'string' ? value.replace(/[ ()-]/g, '') : '';
  const normalized = digits.replace(/^8(\d{10})$/, '+7$1').replace(/^7(\d{10})$/, '+7$1');
  return /^\+7\d{10}$/.test(normalized) ? normalized : '';
}

export function loadConfig(env) {
  const demo = env.EDO_MODE === 'demo';
  const hostedDemo = demo && env.EDO_HOSTED_DEMO === '1';
  const previewMode = demo && !hostedDemo;
  if (!demo && env.EDO_MODE !== 'production') throw new Error('Укажите EDO_MODE=demo или production.');
  const port = Number(env.EDO_PORT || 8792);
  const staffPort = Number(env.EDO_STAFF_PORT || 8793);
  const base = new URL(env.EDO_PUBLIC_URL || (demo ? `http://127.0.0.1:${port}` : ''));
  const bind = env.EDO_BIND || '127.0.0.1';
  const privateAddress = /^(127\.0\.0\.1|10\.\d+\.\d+\.\d+|192\.168\.\d+\.\d+|172\.(1[6-9]|2\d|3[01])\.\d+\.\d+)$/;
  if (![port, staffPort].every((value) => Number.isInteger(value) && value > 0 && value < 65536) ||
      base.pathname !== '/' || base.username || base.password || base.search || base.hash ||
      (demo && port === staffPort) ||
      (demo && !hostedDemo ? (base.protocol !== 'http:' || !privateAddress.test(base.hostname) ||
        !privateAddress.test(bind)) : (base.protocol !== 'https:' || bind !== '127.0.0.1'))) {
    throw new Error('Проверьте адреса и порты сервера.');
  }
  const signingOrigins = new Set([base.origin]);
  for (const value of (env.EDO_ADDITIONAL_SIGN_ORIGINS || '').split(',').map((item) => item.trim()).filter(Boolean)) {
    const url = new URL(value);
    if (url.protocol !== 'https:' || url.origin !== value) throw new Error('Дополнительный адрес подписания должен быть HTTPS-адресом без пути.');
    signingOrigins.add(url.origin);
  }
  const admin = phoneNumber(env.EDO_ADMIN_PHONE);
  const secret = env.EDO_EVIDENCE_KEY || '';
  if (!admin || !/^[!-~]{32,256}$/.test(secret)) {
    throw new Error('Проверьте EDO_ADMIN_PHONE и EDO_EVIDENCE_KEY.');
  }
  const agreement = env.EDO_AGREEMENT_FILE
    ? readFileSync(env.EDO_AGREEMENT_FILE, 'utf8').trim()
    : demo ? 'Демонстрационное соглашение. Используйте вымышленные документы и данные. В рабочем соглашении организация описывает, как устанавливает личность получателя, какие документы подписываются кодом и как сохраняется конфиденциальность ключа ПЭП.' : '';
  if (!agreement || agreement.length > 50_000) throw new Error('Укажите согласованный текст соглашения о ПЭП.');
  const dataDir = resolve(env.EDO_DATA_DIR || 'data');
  mkdirSync(dataDir, { recursive: true, mode: 0o700 });
  const tls = demo ? {
    cert: readFileSync(env.EDO_TLS_CERT),
    key: readFileSync(env.EDO_TLS_KEY)
  } : null;
  const delivery = {
    key: env.EDNA_API_KEY || '',
    telegram: env.EDNA_TELEGRAM_CHANNEL || '',
    max: env.EDNA_MAX_CHANNEL || ''
  };
  const bots = Object.fromEntries(['telegram', 'max'].map((channel) => {
    const prefix = `EDO_${channel.toUpperCase()}_BOT`;
    const token = env[`${prefix}_TOKEN`] || '';
    const secret = env[`${prefix}_WEBHOOK_SECRET`] || '';
    if (token && (!/^[A-Za-z0-9_:-]+$/.test(token) || !/^[A-Za-z0-9_-]{24,256}$/.test(secret))) {
      throw new Error(`Проверьте настройки бота ${channel}.`);
    }
    return [channel, { token, secret }];
  }));
  return { demo, hostedDemo, previewMode, agreementConfigured: Boolean(env.EDO_AGREEMENT_FILE), port, staffPort,
    base: base.origin, signingOrigins, bind, admin, secret, agreement, dataDir, tls, delivery, bots };
}

export function openStore(dataDir) {
  const db = new DatabaseSync(resolve(dataDir, 'staff-edo.sqlite'));
  db.exec(`
    PRAGMA journal_mode = WAL;
    PRAGMA foreign_keys = ON;
    PRAGMA busy_timeout = 5000;
    CREATE TABLE IF NOT EXISTS staff (
      phone TEXT PRIMARY KEY, email TEXT,
      role TEXT NOT NULL CHECK(role IN ('admin', 'employee')), created INTEGER NOT NULL, full_name TEXT
    );
    CREATE TABLE IF NOT EXISTS sessions (
      digest TEXT PRIMARY KEY, phone TEXT NOT NULL REFERENCES staff(phone),
      expires INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS invitations (
      digest TEXT PRIMARY KEY, created INTEGER NOT NULL, expires INTEGER NOT NULL, used INTEGER, sealed_code TEXT, phone TEXT
    );
    CREATE TABLE IF NOT EXISTS device_requests (
      id TEXT PRIMARY KEY, phone TEXT NOT NULL REFERENCES staff(phone),
      created INTEGER NOT NULL, expires INTEGER NOT NULL,
      decision TEXT, session_digest TEXT
    );
    CREATE TABLE IF NOT EXISTS bot_contacts (
      channel TEXT NOT NULL CHECK(channel IN ('telegram', 'max')),
      phone TEXT NOT NULL, user_id INTEGER NOT NULL,
      PRIMARY KEY (channel, phone), UNIQUE (channel, user_id)
    );
    CREATE TABLE IF NOT EXISTS documents (
      id TEXT PRIMARY KEY, owner TEXT NOT NULL REFERENCES staff(phone),
      title TEXT NOT NULL, recipient TEXT NOT NULL, phone TEXT NOT NULL, pdf BLOB NOT NULL,
      sha256 TEXT NOT NULL, agreement TEXT NOT NULL, created INTEGER NOT NULL,
      token TEXT UNIQUE, challenge TEXT, invited INTEGER, invited_by TEXT, expires INTEGER,
      attempts INTEGER NOT NULL DEFAULT 0, cancelled INTEGER, signed INTEGER, evidence TEXT,
      code_length INTEGER NOT NULL DEFAULT 6, delivery_id TEXT, delivery_at INTEGER,
      delivery_state TEXT, delivery_channel TEXT
    );
    CREATE INDEX IF NOT EXISTS documents_created ON documents(created DESC, id DESC);
    CREATE INDEX IF NOT EXISTS documents_owner ON documents(owner, created DESC, id DESC);
  `);
  transaction(db, () => {
    const columns = {
      staff: { full_name: 'TEXT' },
      invitations: { sealed_code: 'TEXT', phone: 'TEXT' },
      documents: {
        code_length: 'INTEGER NOT NULL DEFAULT 6', delivery_id: 'TEXT', delivery_at: 'INTEGER',
        delivery_state: 'TEXT', delivery_channel: 'TEXT'
      }
    };
    for (const [table, additions] of Object.entries(columns)) {
      const existing = new Set(db.prepare(`PRAGMA table_info(${table})`).all().map((item) => item.name));
      for (const [name, type] of Object.entries(additions)) {
        if (!existing.has(name)) db.exec(`ALTER TABLE ${table} ADD COLUMN ${name} ${type}`);
      }
    }
    if (db.prepare('PRAGMA table_info(staff)').all().some((column) => column.name === 'password')) {
      db.exec('PRAGMA secure_delete = ON; ALTER TABLE staff DROP COLUMN password');
    }
  });
  return db;
}

export function transaction(db, work) {
  db.exec('BEGIN IMMEDIATE');
  try {
    const result = work();
    db.exec('COMMIT');
    return result;
  } catch (error) {
    db.exec('ROLLBACK');
    throw error;
  }
}

export function statusOf(doc, now = Date.now()) {
  if (doc.signed) return 'signed';
  if (doc.cancelled) return 'cancelled';
  if (!doc.invited) return 'draft';
  if (doc.expires <= now || doc.attempts >= 5) return 'expired';
  return 'pending';
}

export function summary(doc) {
  return {
    id: doc.id, title: doc.title, recipient: doc.recipient, phone: doc.phone,
    created: doc.created, expires: doc.expires, signed: doc.signed,
    status: statusOf(doc), sha256: doc.sha256, delivery: doc.delivery_state,
    deliveryChannel: doc.delivery_channel
  };
}

export function createDocument(db, config, actor, input) {
  const id = input.id;
  const phone = phoneNumber(input.phone);
  const filename = typeof input.filename === 'string'
    ? input.filename.split(/[\\/]/).at(-1).replace(/\.pdf$/i, '').trim().slice(0, 120).toWellFormed() : '';
  const typedTitle = typeof input.title === 'string' ? input.title.trim() : '';
  const title = typedTitle || filename;
  const recipient = (typeof input.recipient === 'string' ? input.recipient.trim() : '') || phone;
  if (typeof id !== 'string' || !/^[a-f\d]{8}(?:-[a-f\d]{4}){3}-[a-f\d]{12}$/.test(id) ||
      !title || title.length > 120 || !recipient || recipient.length > 120 ||
      !(title + recipient).isWellFormed() || /[\x00-\x1f\x7f]/.test(title + recipient) ||
      !phone || input.identityConfirmed !== true) {
    throw new RequestError(400, 'Укажите название, ФИО, телефон +7 и подтвердите, что номер принадлежит клиенту.');
  }
  if (typeof input.pdf !== 'string' || input.pdf.length > Math.ceil(maxPdfBytes / 3) * 4 ||
      !/^[A-Za-z\d+/]+={0,2}$/.test(input.pdf) || input.pdf.length % 4 !== 0) {
    throw new RequestError(400, 'Прикрепите PDF до 10 МиБ.');
  }
  const pdf = Buffer.from(input.pdf, 'base64');
  if (pdf.length > maxPdfBytes || !/^%PDF-\d\.\d/.test(pdf.subarray(0, 16).toString('ascii')) ||
      !/%%EOF\s*$/.test(pdf.subarray(-1024).toString('latin1'))) {
    throw new RequestError(400, 'Ожидается файл PDF до 10 МиБ.');
  }
  const hash = sha256(pdf);
  return transaction(db, () => {
    const existing = db.prepare('SELECT * FROM documents WHERE id = ?').get(id);
    if (existing) {
      if (existing.owner !== actor.phone || existing.sha256 !== hash ||
          existing.title !== title || existing.recipient !== recipient || existing.phone !== phone) {
        throw new RequestError(409, 'Этот идентификатор документа уже используется.');
      }
      return summary(existing);
    }
    db.prepare(`INSERT INTO documents (id, owner, title, recipient, phone, pdf, sha256, agreement, created)
      VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`)
      .run(id, actor.phone, title, recipient, phone, pdf, hash, config.agreement, Date.now());
    return summary(db.prepare('SELECT * FROM documents WHERE id = ?').get(id));
  });
}
