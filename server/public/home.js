'use strict';

const form = document.getElementById('comment-form');
const accountNote = document.getElementById('account-note');
const login = document.getElementById('login');
const formStatus = document.getElementById('form-status');
const moderation = document.getElementById('moderation');
const moderationStatus = document.getElementById('moderation-status');
const date = new Intl.DateTimeFormat('ru', { dateStyle: 'medium' });
let captchaScript;

async function request(path, data) {
  const options = data === undefined ? {} : {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data)
  };
  const response = await fetch(path, options);
  const result = await response.json();
  if (response.status === 428 && result.captchaKey) return result;
  if (!response.ok) throw new Error(result.error || 'Не удалось выполнить запрос.');
  return result;
}

function renderComments(target, comments, canModerate = false) {
  target.replaceChildren();
  for (const item of comments) {
    const entry = document.createElement('article');
    entry.className = 'comment';
    const name = document.createElement('strong');
    name.textContent = item.name;
    const time = document.createElement('time');
    time.dateTime = new Date(item.created).toISOString();
    time.textContent = date.format(item.created);
    const message = document.createElement('p');
    message.textContent = item.text;
    entry.append(name, time, message);
    if (canModerate) {
      const actions = document.createElement('div');
      actions.className = 'form-actions';
      for (const [decision, caption] of [['approved', 'Опубликовать'], ['rejected', 'Отклонить']]) {
        const button = document.createElement('button');
        button.type = 'button';
        button.className = 'button secondary';
        button.textContent = caption;
        button.addEventListener('click', async () => {
          button.disabled = true;
          try {
            await request('/site/moderation', { id: item.id, decision });
            await refresh();
          } catch (error) {
            moderationStatus.textContent = error.message;
            button.disabled = false;
          }
        });
        actions.append(button);
      }
      entry.append(actions);
    }
    target.append(entry);
  }
}

async function refresh() {
  const { comments, user, loginUrl } = await request('/site/state');
  renderComments(document.getElementById('comment-list'), comments);
  const status = new URLSearchParams(location.search).get('login');
  login.hidden = Boolean(user) || !loginUrl;
  if (loginUrl) login.href = loginUrl;
  form.hidden = !user;
  accountNote.textContent = user ? 'Вы вошли как ' + user.name + '.'
    : !loginUrl ? 'Вход через Яндекс пока не подключён.'
      : status === 'failed' ? 'Не удалось войти. Попробуйте ещё раз.'
        : comments.length ? 'Войдите через Яндекс, чтобы оставить комментарий.'
          : 'Комментариев пока нет. Войдите через Яндекс, чтобы оставить первый.';
  moderation.hidden = !user?.moderator;
  if (user?.moderator) {
    const queue = await request('/site/moderation');
    moderationStatus.textContent = queue.comments.length ? '' : 'Новых комментариев нет.';
    renderComments(document.getElementById('moderation-list'), queue.comments, true);
  }
}

async function challenge(sitekey) {
  if (!captchaScript) {
    captchaScript = new Promise((resolve, reject) => {
      const script = document.createElement('script');
      script.src = 'https://smartcaptcha.cloud.yandex.ru/captcha.js?render=onload';
      script.onload = resolve;
      script.onerror = () => reject(new Error('Не удалось загрузить проверку Яндекса.'));
      document.head.append(script);
    });
  }
  await captchaScript;
  return new Promise((resolve, reject) => {
    if (!window.smartCaptcha) return reject(new Error('Проверка Яндекса недоступна.'));
    const container = document.getElementById('captcha');
    const widget = window.smartCaptcha.render(container, {
      sitekey, invisible: true, callback: (token) => {
        clearTimeout(timer);
        resolve(token);
      }
    });
    const timer = setTimeout(() => reject(new Error('Проверка не завершена. Попробуйте ещё раз.')), 90_000);
    window.smartCaptcha.execute(widget);
  }).finally(() => document.getElementById('captcha').replaceChildren());
}

form.addEventListener('submit', async (event) => {
  event.preventDefault();
  const button = form.querySelector('[type=submit]');
  const text = form.elements.text.value;
  button.disabled = true;
  formStatus.textContent = 'Отправляем…';
  try {
    let result = await request('/site/comments', { text });
    if (result.captchaKey) {
      const captcha = await challenge(result.captchaKey);
      result = await request('/site/comments', { text, captcha });
    }
    if (!result.pending) throw new Error('Не удалось подтвердить отправку комментария.');
    form.reset();
    formStatus.textContent = 'Комментарий отправлен на проверку.';
    await refresh();
  } catch (error) {
    formStatus.textContent = error.message;
  } finally {
    button.disabled = false;
  }
});

document.getElementById('logout').addEventListener('click', async () => {
  try {
    await request('/site/auth/logout', {});
    form.reset();
    await refresh();
  } catch (error) {
    formStatus.textContent = error.message;
  }
});

refresh().catch((error) => { accountNote.textContent = error.message; });
