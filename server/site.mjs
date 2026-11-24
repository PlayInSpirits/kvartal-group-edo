import { readFile } from 'node:fs/promises';

const office = '<a href="tel:+73462626230">+7 (3462) 62-62-30</a>';
const portraits = {
  'Оксана Фёдорова': '2523411', 'Наталья Алексеева': '23500', 'Светлана Пигарева': '719892',
  'Ольга Громова': '5879405', 'Дарья Зеленина': '4485358', 'Алла Матвиец': '12180114',
  'Светлана Кушникова': '1155184', 'Екатерина Верисоцкая': '16245755', 'Ольга Змановская': '43225'
};
const roster = [
  ['Оксана Фёдорова', 'Руководитель агентства, юрист', 'Сопровождает покупку и продажу новостроек, вторичного жилья и загородных объектов.'],
  ['Наталья Алексеева', 'Риелтор', 'Работает со сделками в Сургуте и помогает купить или продать недвижимость в других городах.'],
  ['Светлана Пигарева', 'Риелтор', 'Помогает подобрать жильё и сопровождать дистанционные сделки.'],
  ['Ольга Громова', 'Риелтор', 'Подбор и продажа новостроек и вторичного жилья. Юридическое образование.'],
  ['Дарья Зеленина', 'Риелтор'],
  ['Наталья Покосовская', 'Риелтор'],
  ['Алла Матвиец', 'Риелтор'],
  ['Светлана Кушникова', 'Риелтор'],
  ['Екатерина Верисоцкая', 'Риелтор'],
  ['Ольга Змановская', 'Риелтор'],
  ['Татьяна Ерошенко', 'Риелтор'],
  ['Рамиля Абрамова', 'Риелтор']
];

function person([name, role, description, phone]) {
  const initials = name.split(' ').map((part) => part[0]).join('');
  const contact = phone ? `<a href="tel:+${phone.replace(/\D/g, '')}">${phone}</a>` : office;
  const avatar = portraits[name] ? `<img class="portrait" src="/site/people/${portraits[name]}.png" width="96" height="96" alt="" loading="lazy">`
    : `<span class="initials" aria-hidden="true">${initials}</span>`;
  return `<article class="tile person">${avatar}
    <h3>${name}</h3><p>${role}</p>
    ${description ? `<details><summary>О специалисте</summary><p>${description}</p></details>` : ''}
    <div class="person-contact">${phone ? '' : '<span>Телефон офиса</span>'}${contact}</div></article>`;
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
    <a class="partner avito" href="https://www.avito.ru/surgut/kvartiry?q=%D0%9A%D0%B2%D0%B0%D1%80%D1%82%D0%B0%D0%BB%20%D0%93%D1%80%D1%83%D0%BF%D0%BF"><span>Недвижимость в Сургуте</span><strong>Авито</strong><small>Поиск по названию агентства</small></a>
    <a class="partner cian" href="https://www.cian.ru/company/50432148"><span>Профиль агентства</span><strong>Циан</strong><small>Объекты Kvartal Group</small></a>
    <a class="partner max" href="https://max.ru/channel_id8602264573_biz"><span>Канал агентства</span><strong>MAX</strong><small>Новости Kvartal Group</small></a>
    <a class="partner vk" href="https://vk.ru/kvartalgrupp"><span>Сообщество агентства</span><strong>ВКонтакте</strong><small>Публикации и контакты</small></a>
  </div></section>`;

const services = `<div class="grid">
  <article class="tile"><h2>Покупка</h2><p>Подберём квартиры в новостройках и на вторичном рынке и поможем организовать просмотры.</p><a href="/contacts">Подобрать недвижимость</a></article>
  <article class="tile"><h2>Продажа</h2><p>Обсудим условия продажи вашего объекта, подготовку документов и порядок сделки.</p><a href="/contacts">Обсудить продажу</a></article>
  <article class="tile"><h2>Аренда</h2><p>Поможем с поиском жилых или коммерческих помещений.</p><a href="/contacts">Уточнить варианты</a></article>
</div>`;

const pages = {
  '/': {
    title: 'Агентство недвижимости',
    content: () => `<section class="hero">
      <div class="hero-brand"><img src="/site/kvartal-banner.png?v=5" alt="Kvartal Group на фоне ночного города" width="2172" height="724"></div>
      <div class="hero-cover"><div class="frame"><p class="label">Агентство недвижимости · с 2016 года</p>
      <h1>Недвижимость<br>без границ</h1><p class="hero-text">Помогаем купить, продать и арендовать недвижимость. Сопровождаем сделки дистанционно.</p>
      <div class="actions"><a class="button primary" href="/contacts">Обсудить сделку</a><a class="button" href="/services">Посмотреть услуги</a></div></div></div>
    </section>
    <div class="frame">
      <section class="nation section"><h2>Работаем со всеми городами России</h2><p>Проводим сделки дистанционно. Поможем разобраться с документами и согласовать этапы без поездки в другой город.</p></section>
      <section class="city-box section"><h2>Контакты по городам</h2>${cityLinks()}</section>
      ${carousel}
    </div>`
  },
  '/services': {
    title: 'Услуги',
    content: () => `<div class="frame page"><header class="page-title"><p class="label">Kvartal Group</p><h1>Услуги агентства</h1></header>
      ${services}<section class="nation section"><h2>Дистанционная сделка</h2><p>Обсудим задачу, подберём объект и согласуем последовательность действий онлайн.</p><a class="button primary" href="/contacts">Связаться с риелтором</a></section></div>`
  },
  '/team': {
    title: 'Команда',
    content: () => `<div class="frame page"><header class="page-title"><p class="label">Kvartal Group</p><h1>Команда риелторов</h1></header>
      <section class="leader" aria-label="Руководитель агентства">${person(roster[0])}</section>
      <section class="section"><h2>Специалисты</h2><div class="grid city-team">${roster.slice(1).map(person).join('')}</div></section></div>`
  },
  '/contacts': {
    title: 'Контакты',
    content: (params) => {
      const city = params.get('city') === 'spb' ? 'spb' : 'surgut';
      const contacts = city === 'surgut' ? roster.slice(0, 3) : [['Светлана', 'Контакт по Санкт-Петербургу']];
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
    '/favicon.ico': ['image/png', await read('favicon.png')]
  };
  for (const id of Object.values(portraits)) {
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
