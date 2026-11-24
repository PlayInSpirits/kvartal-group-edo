import { readFile } from 'node:fs/promises';
import { roster } from './team.mjs';

const office = '<a href="tel:+73462626230">+7 (3462) 62-62-30</a>';
function person({ id, name, role = 'Риелтор', impression, phone, portrait, photoSource }) {
  const initials = name.split(' ').map((part) => part[0]).join('');
  const profile = id ? `https://agencies.domclick.ru/agent/${id}` : '';
  const avatar = portrait ? `<img class="portrait" src="/site/people/${id}.png" width="96" height="96" alt="" loading="lazy">`
    : `<span class="initials" aria-hidden="true">${initials}</span>`;
  const displayPhone = phone?.replace(/^(\+7)(\d{3})(\d{3})(\d{2})(\d{2})$/, '$1 $2 $3-$4-$5');
  const photo = photoSource ? `<a class="photo-source" href="${photoSource}" aria-label="Источник фотографии — профессиональный канал ${name}">${avatar}</a>` : avatar;
  return `<article class="tile person">${photo}
    <h3>${name}</h3><p>${role}</p>
    ${impression ? `<details class="impression"><summary>Впечатления клиентов</summary><p>${impression.text}</p>
      <a href="${profile}/reviews">На основе ${impression.reviews} · Домклик</a></details>` : ''}
    ${phone ? `<div class="person-contact"><a href="tel:${phone}">${displayPhone}</a>
      <a class="profile-source" href="${profile}">Профиль и телефон на Домклик</a></div>` : ''}</article>`;
}

const cityNames = { surgut: 'Сургут', spb: 'Санкт-Петербург' };
function cityLinks(active) {
  return `<nav class="city-links" aria-label="Выбор города">${Object.entries(cityNames).map(([key, label]) =>
    `<a class="button" href="/contacts?city=${key}"${active === key ? ' aria-current="page"' : ''}>${label}</a>`
  ).join('')}</nav>`;
}

const carousel = `<section class="section partner-section" aria-labelledby="partners-title">
  <div class="section-heading"><h2 id="partners-title">Партнёры и сервисы</h2>
    <div class="carousel-controls" hidden>
      <button type="button" data-slide="-1" aria-label="Предыдущая карточка">←</button>
      <button type="button" data-slide="1" aria-label="Следующая карточка">→</button>
    </div>
  </div>
  <div class="carousel" tabindex="0" aria-label="Карточки партнёров и сервисов">
    <a class="partner domclick" href="https://agencies.domclick.ru/agency/272959"><span>Мы сотрудничаем с</span><strong>Домклик</strong><small>Объявления агентства и отзывы</small></a>
    <a class="partner telegram" href="https://t.me/kvartalgrupp"><span>Канал агентства</span><strong>Telegram</strong><small>Новости и подборки недвижимости</small></a>
    <a class="partner avito" href="https://www.avito.ru/brands/i84592159?src=sharing"><span>Профиль агентства</span><strong>Авито</strong><small>Объявления Kvartal Group</small></a>
    <a class="partner cian" href="https://www.cian.ru/company/50432148"><span>Профиль агентства</span><strong>Циан</strong><small>Объекты Kvartal Group</small></a>
    <a class="partner max" href="https://max.ru/channel_id8602264573_biz"><span>Канал агентства</span><strong>MAX</strong><small>Новости Kvartal Group</small></a>
    <a class="partner vk" href="https://vk.ru/kvartalgrupp"><span>Сообщество агентства</span><strong>ВКонтакте</strong><small>Публикации и контакты</small></a>
  </div></section>`;

const pages = {
  '/': {
    title: 'Агентство недвижимости',
    content: () => `<h1 class="sr-only">Kvartal Group — агентство недвижимости</h1>
    <div class="hero-brand"><img src="/site/kvartal-banner.png?v=5" alt="Kvartal Group на фоне ночного города" width="2172" height="724"></div>
    <div class="frame">
      <div class="feature-rows">
        <section class="feature"><div class="feature-copy">
          <h2>Сделка там,<br>где удобно</h2><p>Подберём варианты, поможем с документами и сопроводим сделку дистанционно.</p>
          <a class="button primary" href="/contacts">Обсудить сделку</a>
        </div><div class="feature-image residence" aria-hidden="true"></div></section>
        <section class="feature feature-cities"><div class="feature-copy">
          <h2>Два города.<br>Вся Россия.</h2><p>Работаем по всей стране. В Сургуте и Санкт-Петербурге есть контакты агентства.</p>
          ${cityLinks()}
        </div><div class="feature-image city-view" aria-hidden="true"></div></section>
        <section class="feature"><div class="feature-copy"><h2>Есть с кем<br>обсудить сделку</h2>
          <p><strong>Оксана Фёдорова</strong><br>Руководитель агентства, юрист</p>
          <a class="button" href="/team">Познакомиться с командой</a>
        </div><img class="feature-image" src="/site/people/2523411.png" alt="Оксана Фёдорова"></section>
      </div>
      ${carousel}
    </div>
    <section class="home-contact"><div class="frame office"><div>
      <h2>Обсудим вашу сделку</h2><address>Сургут · проспект Ленина, 21, кабинет 516</address>
    </div><div class="actions"><a class="button primary" href="tel:+73462626230">+7 (3462) 62-62-30</a>
      <a class="button" href="/contacts">Контакты</a></div></div></section>`
  },
  '/team': {
    title: 'Лицо агентства',
    content: () => `<div class="frame page"><header class="page-title"><p class="label">Kvartal Group</p><h1>Лицо агентства</h1></header>
      <section class="leader" aria-label="Руководитель агентства">${person(roster[0])}</section>
      <section class="section"><h2>Специалисты</h2><div class="grid city-team">${roster.slice(1).map(person).join('')}</div></section></div>`
  },
  '/contacts': {
    title: 'Контакты',
    content: (params) => {
      const city = params.get('city') === 'spb' ? 'spb' : 'surgut';
      const contacts = city === 'surgut' ? roster.slice(0, 3) : [{ name: 'Светлана', role: 'Контакт по Санкт-Петербургу' }];
      return `<div class="frame page">
        <header class="page-title"><p class="label">Kvartal Group</p><h1>Контакты</h1></header>
        ${cityLinks(city)}
        <section class="section" aria-label="Специалисты"><h2>${cityNames[city]}</h2>
          <div class="grid city-team">${contacts.map(person).join('')}</div></section>
        <section class="office"><div><h2>Офис в Сургуте</h2><address>Проспект Ленина, 21<br>5 этаж, кабинет 516</address>
          <div class="phones">${office}<a href="tel:+79324122913">+7 932 412-29-13</a></div></div>
          <div class="actions"><a class="button" href="https://2gis.ru/surgut/firm/70000001032617652">Маршрут в 2ГИС</a></div></section></div>`;
    }
  }
};

export async function siteService({ send }) {
  const read = (name) => readFile(new URL(`./public/${name}`, import.meta.url));
  const layout = await read('home.html').then((value) => value.toString());
  const assets = {
    '/site/home.css': ['text/css; charset=utf-8', await read('home.css')],
    '/site/home.js': ['text/javascript; charset=utf-8', await read('home.js')],
    '/site/kvartal-banner.png': ['image/png', await read('kvartal-banner.png')],
    '/site/residence.jpg': ['image/jpeg', await read('residence.jpg')],
    '/site/city.jpg': ['image/jpeg', await read('city.jpg')],
    '/favicon.ico': ['image/png', await read('favicon.png')]
  };
  for (const { id } of roster.filter((agent) => agent.portrait)) {
    assets[`/site/people/${id}.png`] = ['image/png', await read(`people/${id}.png`)];
  }
  return (req, res, { pathname, searchParams }) => {
    if (req.method !== 'GET' && req.method !== 'HEAD') return false;
    if (Object.hasOwn(assets, pathname)) {
      send(res, 200, ...assets[pathname], { 'Cache-Control': 'public, max-age=600' });
      return true;
    }
    if (!Object.hasOwn(pages, pathname)) return false;
    const page = pages[pathname];
    const html = layout.replace('{{title}}', page.title).replace('{{content}}', page.content(searchParams));
    send(res, 200, 'text/html; charset=utf-8', html, {
      'Content-Security-Policy': "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'"
    });
    return true;
  };
}
