'use strict';

const byId = (id) => document.getElementById(id);
const endpoint = location.pathname;
const consent = byId('consent');
const submit = byId('submit');
const form = byId('form');
const code = byId('code');
const pdf = byId('pdf');
let busy = false;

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

function message(text) {
  const element = byId('message');
  element.textContent = text;
  element.classList.toggle('error', Boolean(text));
  element.hidden = !text;
}

function updateButtons() {
  submit.disabled = !consent.checked || busy;
}

function signed(at) {
  byId('label').textContent = 'Подписано';
  byId('controls').hidden = true;
  pdf.hidden = true;
  byId('description').textContent = 'Подтверждено ' + new Date(at).toLocaleString('ru-RU');
  code.value = '';
  message('');
}

pdf.addEventListener('click', () => { consent.disabled = false; });
consent.addEventListener('change', updateButtons);
form.addEventListener('submit', async (event) => {
  event.preventDefault();
  if (submit.disabled) return;
  busy = true;
  updateButtons();
  try {
    const result = await api('sign', { code: code.value.trim(), consent: consent.checked });
    signed(result.signedAt);
  } catch (error) {
    message(error.message);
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
    if (doc.signed) return signed(doc.signed);
    if (doc.status !== 'pending') throw new Error('Ссылка недействительна. Попросите сотрудника прислать новую.');
    const digits = doc.codeLength === 6 ? 6 : 8;
    code.maxLength = digits;
    code.pattern = '[0-9]{' + digits + '}';
    byId('description').textContent = 'Откройте PDF, прочитайте соглашение и введите ' + digits + ' цифр из сообщения.';
    pdf.href = endpoint + '/pdf';
    pdf.hidden = false;
    byId('agreement').textContent = doc.agreement;
    byId('controls').hidden = false;
    form.hidden = false;
    updateButtons();
  } catch (error) {
    byId('description').textContent = error.message;
  }
}

load();
