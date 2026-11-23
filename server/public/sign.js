'use strict';

const byId = (id) => document.getElementById(id);
const endpoint = location.pathname;
const consent = byId('consent');
const send = byId('send');
const submit = byId('submit');
const form = byId('form');
const code = byId('code');
let cooldownUntil = 0;
let busy = false;
let opened = false;

async function api(action, payload) {
  const options = payload ? {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(payload)
  } : {};
  let response;
  try {
    response = await fetch(`${endpoint}/${action}`, options);
  } catch {
    throw new Error('Не удалось связаться с сервером. Проверьте подключение.');
  }
  const result = await response.json();
  if (!response.ok) throw new Error(result.error || 'Операция не выполнена.');
  return result;
}

function message(text, error = false) {
  const element = byId('message');
  element.textContent = text;
  element.classList.toggle('error', error);
  element.hidden = !text;
}

function updateButtons() {
  const remaining = Math.max(0, Math.ceil((cooldownUntil - Date.now()) / 1000));
  send.textContent = remaining ? `Повторить через ${remaining} с` : 'Получить код по СМС';
  send.disabled = !opened || !consent.checked || busy || remaining > 0;
  submit.disabled = !opened || !consent.checked || busy;
}

function signed(at) {
  byId('label').textContent = 'Подписано';
  byId('controls').hidden = true;
  byId('description').textContent = 'Подтверждено ' + new Date(at).toLocaleString('ru-RU');
  code.value = '';
  message('');
}

byId('pdf').addEventListener('click', () => {
  opened = true;
  updateButtons();
});
consent.addEventListener('change', updateButtons);
send.addEventListener('click', async () => {
  busy = true;
  updateButtons();
  try {
    const result = await api('code', {});
    cooldownUntil = Date.now() + result.resendAfterSeconds * 1000;
    form.hidden = false;
    code.value = '';
    code.focus();
    message('Код отправлен. Он действует 5 минут.');
  } catch (error) {
    message(error.message, true);
  } finally {
    busy = false;
    updateButtons();
  }
});
form.addEventListener('submit', async (event) => {
  event.preventDefault();
  if (submit.disabled) return;
  busy = true;
  updateButtons();
  try {
    const result = await api('sign', { code: code.value.trim(), consent: consent.checked });
    signed(result.signedAt);
  } catch (error) {
    message(error.message, true);
  } finally {
    busy = false;
    updateButtons();
  }
});

async function load() {
  try {
    const doc = await api('info');
    byId('demo').hidden = !doc.demo;
    byId('title').textContent = doc.title;
    byId('pdf').href = endpoint + '/pdf';
    byId('pdf').hidden = false;
    if (doc.signed) return signed(doc.signed);
    byId('description').textContent = `Код для подписи поступит на номер ${doc.phone}.`;
    byId('agreement').textContent = doc.agreement;
    byId('controls').hidden = false;
    // Allow a code already received in another tab or before a page reload.
    form.hidden = false;
    updateButtons();
    setInterval(updateButtons, 500);
  } catch (error) {
    byId('description').textContent = error.message;
  }
}

load();
