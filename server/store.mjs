import { DatabaseSync } from 'node:sqlite';
import { createHash, createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import { mkdirSync, readFileSync } from 'node:fs';
import { resolve } from 'node:path';

export const maxPdfBytes = 10 * 1024 * 1024;
export const invitationMs = 7 * 24 * 60 * 60 * 1000;
export const codeMs = 5 * 60 * 1000;
export const resendMs = 60_000;
export const sha256 = (value) => createHash('sha256').update(value).digest('hex');
export const mac = (key, value) => createHmac('sha256', key).update(value).digest('hex');
export const equal = (a, b) => timingSafeEqual(Buffer.from(sha256(a), 'hex'), Buffer.from(sha256(b), 'hex'));

export class RequestError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

export function loadConfig(env) {
  const demo = env.EDO_MODE === 'demo';
  if (!demo && env.EDO_MODE !== 'production') throw new Error('Укажите EDO_MODE=demo или production.');
  const port = Number(env.EDO_PORT || 8787);
  const base = new URL(env.EDO_PUBLIC_URL || (demo ? `http://127.0.0.1:${port}` : ''));
  if (!Number.isInteger(port) || port < 1 || port > 65535 ||
      base.pathname !== '/' || base.username || base.password || base.search || base.hash ||
      (demo ? (base.protocol !== 'http:' || !['127.0.0.1', '10.0.2.2'].includes(base.hostname))
        : base.protocol !== 'https:')) {
    throw new Error('Проверьте EDO_PORT и EDO_PUBLIC_URL.');
  }
  const bind = env.EDO_BIND || '127.0.0.1';
  if (demo && bind !== '127.0.0.1') throw new Error('Демо-сервер доступен только через loopback.');
  const admin = env.EDO_ADMIN_TOKEN || '';
  const secret = env.EDO_EVIDENCE_KEY || '';
  if (![admin, secret].every((key) => /^[!-~]{32,256}$/.test(key)) || admin === secret) {
    throw new Error('Задайте два разных случайных ключа EDO_ADMIN_TOKEN и EDO_EVIDENCE_KEY.');
  }
  const agreement = env.EDO_AGREEMENT_FILE
    ? readFileSync(env.EDO_AGREEMENT_FILE, 'utf8').trim()
    : demo ? 'Тестовое соглашение. В демонстрации ввод одноразового кода подтверждает действие от имени указанного получателя. Код следует держать в тайне.' : '';
  if (!agreement || agreement.length > 50_000 || (!demo && !env.SMS_RU_API_ID)) {
    throw new Error('Укажите текст соглашения и ключ SMS.RU для рабочего режима.');
  }
  const dataDir = resolve(env.EDO_DATA_DIR || 'data');
  mkdirSync(dataDir, { recursive: true, mode: 0o700 });
  return {
    demo, port, base: base.origin, bind, admin, secret, agreement, dataDir,
    smsApiId: env.SMS_RU_API_ID, smsSender: env.SMS_RU_SENDER
  };
}

export function openStore(dataDir) {
  const db = new DatabaseSync(resolve(dataDir, 'edo.sqlite'));
  db.exec(`
    PRAGMA journal_mode = WAL;
    PRAGMA foreign_keys = ON;
    PRAGMA busy_timeout = 5000;
    CREATE TABLE IF NOT EXISTS documents (
      id TEXT PRIMARY KEY, token TEXT NOT NULL UNIQUE, title TEXT NOT NULL,
      recipient TEXT NOT NULL, phone TEXT NOT NULL, pdf BLOB NOT NULL,
      sha256 TEXT NOT NULL, agreement TEXT NOT NULL, created INTEGER NOT NULL,
      expires INTEGER NOT NULL, cancelled INTEGER, signed INTEGER,
      invitation_state TEXT NOT NULL DEFAULT 'new', invitation_at INTEGER,
      evidence TEXT
    );
    CREATE TABLE IF NOT EXISTS codes (
      document_id TEXT PRIMARY KEY REFERENCES documents(id),
      challenge TEXT NOT NULL, digest TEXT NOT NULL, expires INTEGER NOT NULL,
      attempts INTEGER NOT NULL DEFAULT 0, sent INTEGER NOT NULL DEFAULT 0
    );
    CREATE TABLE IF NOT EXISTS sms_requests (
      at INTEGER NOT NULL, phone TEXT NOT NULL, document_id TEXT NOT NULL, kind TEXT NOT NULL
    );
    CREATE INDEX IF NOT EXISTS sms_requests_at ON sms_requests(at);
    CREATE INDEX IF NOT EXISTS documents_created ON documents(created DESC, id DESC);
  `);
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
  if (doc.expires <= now) return 'expired';
  return 'pending';
}

export function summary(doc, config) {
  return {
    id: doc.id, title: doc.title, recipient: doc.recipient, phone: doc.phone,
    sha256: doc.sha256, created: doc.created, expires: doc.expires,
    signed: doc.signed, status: statusOf(doc), invitation: doc.invitation_state,
    link: `${config.base}/s/${doc.token}`
  };
}

export function createDocument(db, config, input) {
  const id = input.id;
  const title = typeof input.title === 'string' ? input.title.trim() : '';
  const recipient = typeof input.recipient === 'string' ? input.recipient.trim() : '';
  let phone = typeof input.phone === 'string' ? input.phone.replace(/[ ()-]/g, '') : '';
  phone = phone.replace(/^8(\d{10})$/, '+7$1').replace(/^7(\d{10})$/, '+7$1');
  if (typeof id !== 'string' || !/^[a-f\d]{8}(?:-[a-f\d]{4}){3}-[a-f\d]{12}$/.test(id) ||
      !title || title.length > 120 || !recipient || recipient.length > 120 ||
      /[\x00-\x1f\x7f]/.test(title + recipient) || !/^\+7\d{10}$/.test(phone)) {
    throw new RequestError(400, 'Укажите название, ФИО и телефон в формате +7.');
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
  const now = Date.now();
  return transaction(db, () => {
    const existing = db.prepare('SELECT * FROM documents WHERE id = ?').get(id);
    if (existing) {
      if (existing.sha256 !== hash || existing.title !== title ||
          existing.recipient !== recipient || existing.phone !== phone) {
        throw new RequestError(409, 'Документ с таким идентификатором уже существует.');
      }
      return summary(existing, config);
    }
    db.prepare(`INSERT INTO documents
      (id, token, title, recipient, phone, pdf, sha256, agreement, created, expires)
      VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`).run(
      id, randomBytes(24).toString('base64url'), title, recipient, phone, pdf, hash,
      config.agreement, now, now + invitationMs
    );
    return summary(db.prepare('SELECT * FROM documents WHERE id = ?').get(id), config);
  });
}

export function reserveSms(db, doc, kind, now) {
  db.prepare('DELETE FROM sms_requests WHERE at <= ?').run(now - 24 * 60 * 60 * 1000);
  const recent = db.prepare(`SELECT
    COUNT(*) AS total, COUNT(CASE WHEN phone = ? THEN 1 END) AS recipient,
    COUNT(CASE WHEN document_id = ? AND kind = ? THEN 1 END) AS document,
    MAX(CASE WHEN document_id = ? AND kind = ? THEN at END) AS last
    FROM sms_requests`).get(doc.phone, doc.id, kind, doc.id, kind);
  if (recent.total >= 150 || recent.recipient >= 20 || recent.document >= 5 ||
      (recent.last !== null && now - recent.last < resendMs)) {
    throw new RequestError(429, 'Лимит СМС. Повторите запрос позже.');
  }
  db.prepare('INSERT INTO sms_requests VALUES (?, ?, ?, ?)').run(now, doc.phone, doc.id, kind);
}
