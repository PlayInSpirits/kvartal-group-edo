import { createHmac } from 'node:crypto';
import { equal, phoneNumber, RequestError, transaction } from './store.mjs';

const maxOrigin = 'https://platform-api2.max.ru';
const contactPrompt = 'Поделитесь своим номером, чтобы получать приглашения на подписание в этом чате.';
const positiveId = (value) => Number.isSafeInteger(value) && value > 0;

async function request(url, payload, headers = {}) {
  let response;
  let result;
  try {
    response = await fetch(url, {
      method: 'POST', headers: { ...headers, 'Content-Type': 'application/json' },
      body: JSON.stringify(payload), redirect: 'error', signal: AbortSignal.timeout(8_000)
    });
    result = await response.json();
  } catch {
    throw new RequestError(502, 'Мессенджер не подтвердил приём сообщения.');
  }
  if (!response.ok || result?.ok === false || result?.success === false || result?.code) {
    throw new RequestError(502, 'Мессенджер отклонил запрос. Проверьте настройки бота и чат.');
  }
  return result;
}

function telegram(token, method, payload) {
  return request(`https://api.telegram.org/bot${token}/${method}`, payload);
}

function max(token, path, payload) {
  return request(`${maxOrigin}/${path}`, payload, { Authorization: token });
}

function verifiedMaxPhone(token, attachment, userId) {
  const { vcf_info: raw, hash, max_info: owner } = attachment?.payload ?? {};
  if (typeof raw !== 'string' || typeof hash !== 'string' || (owner?.user_id && owner.user_id !== userId)) return '';
  const vcard = raw.replaceAll('\\r\\n', '\r\n');
  const expected = createHmac('sha256', token).update(vcard).digest('hex');
  if (!equal(hash.toLowerCase(), expected)) return '';
  const numbers = [...vcard.matchAll(/^TEL(?:;[^:\r\n]*)?:(?:tel:)?([^\r\n]+)$/gmi)];
  return numbers.length === 1 ? phoneNumber(numbers[0][1].trim()) : '';
}

function telegramContact(update) {
  const msg = update?.message;
  if (msg?.chat?.type !== 'private' || !positiveId(msg.from?.id) || msg.chat.id !== msg.from.id) return {};
  const start = typeof msg.text === 'string' && /^\/start(?:\s|$)/.test(msg.text);
  if (!start && !msg.contact) return {};
  return { id: msg.from.id, prompt: start || !!msg.contact,
    phone: msg.contact?.user_id === msg.from.id ? phoneNumber(msg.contact.phone_number) : '' };
}

function maxContact(update, token) {
  if (update?.update_type === 'bot_started' && positiveId(update.user?.user_id)) {
    return { id: update.user.user_id, prompt: true };
  }
  const msg = update?.message;
  const id = msg?.sender?.user_id;
  if (update?.update_type !== 'message_created' || msg?.recipient?.chat_type !== 'dialog' ||
      !positiveId(id) || msg.sender.is_bot) return {};
  const attachments = Array.isArray(msg.body?.attachments) ? msg.body.attachments : [];
  const contact = attachments.find((item) => item?.type === 'contact');
  return { id, prompt: !!contact, phone: verifiedMaxPhone(token, contact, id) };
}

export function botEndpoint(config, channel, headers) {
  const bot = config.bots[channel];
  const name = channel === 'telegram' ? 'x-telegram-bot-api-secret-token' : 'x-max-bot-api-secret';
  if (!bot.token) throw new RequestError(404, 'Маршрут не подключён.');
  if (typeof headers[name] !== 'string' || !equal(headers[name], bot.secret)) {
    throw new RequestError(403, 'Запрос не подтверждён.');
  }
  return bot;
}

export async function handleBotUpdate(config, db, channel, bot, update) {
  const { id, phone, prompt } = channel === 'telegram' ? telegramContact(update) : maxContact(update, bot.token);
  if (!prompt) return;
  if (phone && (!config.previewMode || phone === config.admin)) {
    transaction(db, () => {
      db.prepare('DELETE FROM bot_contacts WHERE channel = ? AND user_id = ? AND phone <> ?').run(channel, id, phone);
      db.prepare(`INSERT INTO bot_contacts (channel, phone, user_id) VALUES (?, ?, ?)
        ON CONFLICT (channel, phone) DO UPDATE SET user_id = excluded.user_id`).run(channel, phone, id);
    });
  }
  const linked = phone && (!config.previewMode || phone === config.admin);
  const text = linked ? 'Номер подключён. Приглашения на подписание будут приходить в этот чат.'
    : phone ? 'В тестовом режиме доступен только номер администратора.' : contactPrompt;
  if (channel === 'telegram') {
    await telegram(bot.token, 'sendMessage', {
      chat_id: id, text,
      reply_markup: linked ? { remove_keyboard: true } : {
        keyboard: [[{ text: 'Поделиться номером', request_contact: true }]], resize_keyboard: true, one_time_keyboard: true
      }
    });
  } else {
    await max(bot.token, `messages?user_id=${id}`, { text, ...(linked ? {} : { attachments: [{
      type: 'inline_keyboard', payload: { buttons: [[{ type: 'request_contact', text: 'Поделиться номером' }]] }
    }] }) });
  }
}

export async function sendBotMessage(config, target, text) {
  const { token } = config.bots[target.channel];
  if (target.channel === 'telegram') {
    await telegram(token, 'sendMessage', { chat_id: target.userId, text, link_preview_options: { is_disabled: true } });
  } else {
    await max(token, `messages?user_id=${target.userId}&disable_link_preview=true`, { text });
  }
}
