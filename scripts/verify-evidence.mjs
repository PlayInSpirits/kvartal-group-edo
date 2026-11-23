import { readFileSync } from 'node:fs';
import { equal, mac, sha256 } from '../server/store.mjs';

const [pdfPath, recordPath] = process.argv.slice(2);
const key = process.env.EDO_EVIDENCE_KEY;

try {
  if (!pdfPath || !recordPath || !key) {
    throw new Error('Укажите EDO_EVIDENCE_KEY, путь к исходному PDF и путь к протоколу JSON.');
  }
  const { record, serverHmacSha256 } = JSON.parse(readFileSync(recordPath, 'utf8'));
  if (record?.version !== 1 || !['SMS_OTP', 'MESSENGER_OTP'].includes(record.method) || record.consent !== true ||
      typeof record.agreement !== 'string' || typeof serverHmacSha256 !== 'string' ||
      !equal(serverHmacSha256, mac(key, `evidence:${JSON.stringify(record)}`)) ||
      record.agreementSha256 !== sha256(record.agreement) ||
      record.documentSha256 !== sha256(readFileSync(pdfPath))) {
    throw new Error('Проверка протокола или PDF не пройдена.');
  }
  console.log(`Протокол подтверждён · ${record.mode} · ${record.signedAt}`);
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
}
