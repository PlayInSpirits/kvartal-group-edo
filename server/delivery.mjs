import { RequestError } from './store.mjs';

export function deliveryTarget(config, channel, phone) {
  if (!['telegram', 'max'].includes(channel)) throw new RequestError(400, 'Выберите Telegram или MAX.');
  const subject = config.delivery[channel];
  if (!config.delivery.key || !subject) {
    if (config.demo) return { channel, preview: true };
    throw new RequestError(503, 'На сервере ещё не подключён выбранный канал доставки.');
  }
  if (config.demo && phone !== config.admin) {
    throw new RequestError(403, 'В тестовом контуре отправка доступна только на номер владельца.');
  }
  return { channel, subject, preview: false };
}

export async function deliver(config, target, id, phone, text) {
  if (target.preview) return;
  try {
    const response = await fetch(`https://app.edna.ru/api/v1/out-messages/${target.channel}`, {
      method: 'POST',
      headers: { 'X-API-KEY': config.delivery.key, 'Content-Type': 'application/json' },
      redirect: 'error', signal: AbortSignal.timeout(10_000),
      body: JSON.stringify({
        outMessageId: id, from: target.subject, to: { value: phone, type: 'PHONE' },
        content: { type: 'TEXT', text }
      })
    });
    if (response.ok && (await response.json()).outMessageId === id) return;
  } catch {
    // The operator may have accepted a request even when its response was interrupted.
  }
  throw new RequestError(502, 'Провайдер не подтвердил приём сообщения. Проверьте канал и номер.');
}
