'use strict';

const $ = (selector, root = document) => root.querySelector(selector);
const $$ = (selector, root = document) => Array.from(root.querySelectorAll(selector));
const main = $('#content');
const modal = $('#search');
const query = $('#query');
const mobile = matchMedia('(max-width: 930px)');
const format = n => new Intl.NumberFormat('ru-RU').format(n);
const fold = text => text.toLowerCase().replaceAll('ё', 'е').replace(/\s+/g, ' ').trim();
const escapeHTML = text => String(text).replaceAll('&', '&amp;').replaceAll('<', '&lt;')
  .replaceAll('>', '&gt;').replaceAll('"', '&quot;');
const icon = (name, size = 19) => `<svg width="${size}" height="${size}" class="icon" viewBox="0 0 24 24"
  stroke="currentColor" fill="none" stroke-width="1.85" stroke-linecap="round" stroke-linejoin="round"
  aria-hidden="true">${window.siteIcons[name]}</svg>`;
const pixel = name => `<i class="pixel ${name}" aria-hidden="true"></i>`;
const tool = (action, name, title) => `<button type="button" class="tool" data-action="${action}"
  title="${title}" aria-label="${title}">${icon(name)}</button>`;

function read(key, fallback) {
  try { return localStorage.getItem('wayfarer:' + key) || fallback; }
  catch { return fallback; }
}

function persist(key, value) {
  try { localStorage.setItem('wayfarer:' + key, value); }
  catch { notify('Изменения сохранятся только до закрытия страницы'); }
}

let toastTimer;
function notify(text) {
  const toast = $('#toast');
  toast.textContent = text;
  toast.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { toast.hidden = true; }, 2500);
}

const topics = {
  Architecture: ['Архитектура', 'Layers', 'Устройство мода, связи между модулями и жизненный цикл данных.'],
  Analysis: ['Анализ кода', 'CodeXml', 'Качество кода, алгоритмы, потоки и технический долг.'],
  Performance: ['Производительность', 'Gauge', 'Нагрузка на процессор, память и видеокарту. Методика замеров.'],
  Systems: ['Подсистемы', 'Blocks', 'Карты 2D и 3D, миникарта, интерфейс, хранение и сеть.'],
  Testing: ['Тестирование', 'FlaskConical', 'Покрытие кода, сценарии тестов и регрессионные проверки.'],
  Roadmap: ['План развития', 'Route', 'Приоритеты исправлений, рефакторинг и оптимизация.'],
  Library: ['Справка по моду', 'BookOpen', 'Руководства для игроков, история версий и отчёты о 3D-карте.'],
};

const tableNames = {
  ModuleDependencies: 'Матрица зависимостей модулей', Dependencies: 'Связи между файлами',
  Methods: 'Сложность методов', Types: 'Классы и интерфейсы', History: 'История изменений файлов',
  Snapshots: 'Срезы проекта', Review: 'Места для проверки кода', ThreadSites: 'Потоки и синхронизация',
};
const labels = { home: 'Обзор', modules: 'Все модули', saved: 'Закладки', data: 'Таблицы данных' };
let docs;
let current;
let saved = new Set(read('saved', '').split('|').filter(Boolean));
let layout = read('layout', 'grid') === 'list' ? 'list' : 'grid';
const expanded = new Set();
const modLink = mod => `p/${mod.page}/${mod.anchor}`;
const hash = route => '#' + route.split('/').map(encodeURIComponent).join('/');
const titleOf = section => topics[section]?.[0] || 'Документация';

function themeButton() {
  const dark = document.documentElement.dataset.theme === 'dark';
  const btn = $('[data-action="theme"]');
  btn.title = dark ? 'Включить светлую тему' : 'Включить тёмную тему';
  btn.setAttribute('aria-label', btn.title);
  btn.innerHTML = icon(dark ? 'Sun' : 'Moon', 20);
}

function navLink(route, name, symbol, count = null) {
  const active = current === route || current.startsWith(route + '/');
  return `<a class="nav-link" href="${hash(route)}" ${active ? 'aria-current="page"' : ''}>
    ${symbol ? icon(symbol) : ''}<span>${escapeHTML(name)}</span>
    ${count ? `<small>${count}</small>` : ''}</a>`;
}

function navigation(section) {
  if (section) expanded.add(section);
  $('#nav').innerHTML = navLink('home', 'Обзор', 'House') +
    navLink('modules', labels.modules, 'Boxes', docs.modules.length) +
    navLink('saved', labels.saved, 'Bookmark', saved.size) +
    `<h2>Разделы</h2>` +
    Object.entries(docs.sections).map(([key, entries]) => {
      const [name, symbol] = topics[key];
      const open = expanded.has(key);
      return `${key === 'Library' ? '<hr>' : ''}<button class="nav-link ${section === key ? 'selected' : ''}" data-group="${key}"
        aria-expanded="${open}" aria-controls="group-${key}">${icon(symbol)}<span>${name}</span>${icon('ChevronRight', 16)}</button>
        <div class="subnav" id="group-${key}" ${open ? '' : 'hidden'}>
          ${navLink('section/' + key, 'Все статьи раздела')}
          ${entries.map(id => navLink('p/' + id, docs.pages[id].name)).join('')}
        </div>`;
    }).join('') +
    navLink('p/README', 'Сводный отчёт', 'FileText') + navLink('data', labels.data, 'Database');
  const active = $('#nav a[aria-current]');
  if (active && !mobile.matches) {
    const rect = active.getBoundingClientRect();
    const nav = $('#nav');
    if (rect.top < nav.offsetTop || rect.bottom > nav.offsetTop + nav.offsetHeight) {
      nav.scrollTop += rect.top - nav.offsetHeight / 2;
    }
  }
}

function crumbs(title, parent = '', route = '') {
  $('#crumbs').innerHTML = `<a href="#home">${icon('BookOpen', 18)}Документация</a>
    ${parent ? icon('ChevronRight', 15) + `<a href="${hash(route)}">${parent}</a>` : ''}
    ${icon('ChevronRight', 15)}<span>${escapeHTML(title)}</span>`;
  document.title = title + ' · Wayfarer’s Map';
}

function overview() {
  const sum = key => docs.modules.reduce((n, m) => n + m[key], 0);
  const stats = [
    ['Boxes', docs.modules.length, 'модуля', 'modules'],
    ['Files', sum('files'), 'файл Java', 'p/README/index'],
    ['CodeXml', sum('code'), 'строк кода', 'p/CodeQuality'],
    ['FlaskConical', docs.checks, 'проверок JUnit', 'p/Coverage'],
  ];
  main.innerHTML = `
    <section class="hero">
      <div class="version">${pixel('grass')} Minecraft 1.7.10 <b></b> Forge</div>
      <h1>Wayfarer’s Map</h1>
      <p>Техническая документация мода, разбор архитектуры и&nbsp;результаты тестирования.</p>
      <a class="primary" href="#modules">Каталог модулей ${icon('ArrowRight', 18)}</a>
    </section>
    <div class="stats">
      ${stats.map(([symbol, value, label, route]) =>
        `<a href="${hash(route)}"><span>${icon(symbol, 24)}</span><div><strong>${format(value)}</strong>${label}</div></a>`).join('')}
    </div>
    <section aria-labelledby="topics">
      <div class="section-bar">
        <h2 id="topics">Разделы документации</h2>
        <div class="layouts" role="group" aria-label="Вид разделов">
          ${tool('grid', 'LayoutGrid', 'Карточки')}${tool('list', 'List', 'Список')}
        </div>
      </div>
      <div class="cards">
        ${Object.keys(docs.sections).filter(key => key !== 'Library').map(key => {
          const [name, , description] = topics[key];
          return `<a class="card" href="#section/${key}">
            ${pixel(key)}<div><h3>${name}</h3><p>${description}</p></div>${icon('ArrowUpRight', 20)}
          </a>`;
        }).join('')}
      </div>
    </section>
    <a class="library" href="#section/Library">${icon('BookOpen', 24)}
      <div><h3>${titleOf('Library')}</h3><p>${topics.Library[2]}</p></div>${icon('ArrowRight', 18)}
    </a>`;
  setLayout(layout);
}

function setLayout(mode) {
  layout = mode;
  $('.cards').classList.toggle('list-mode', mode === 'list');
  $$('.layouts button').forEach(button => button.setAttribute('aria-pressed', button.dataset.action === mode));
}

function markButton(route) {
  const marked = saved.has(route);
  const title = marked ? 'Удалить из закладок' : 'В закладки';
  return `<button class="tool mark" data-save="${hash(route)}" aria-label="${title}"
    aria-pressed="${marked}" title="${title}">${icon('Bookmark')}</button>`;
}

function pageHeading(symbol, name, intro = '') {
  return `<div class="page-heading">${symbol}<div><h1>${escapeHTML(name)}</h1>${intro ? `<p>${intro}</p>` : ''}</div></div>`;
}

function resultRow(route, title, caption, symbol = 'FileText') {
  return `<div class="result-row"><a href="${hash(route)}">
    ${icon(symbol, 21)}<div><strong>${escapeHTML(title)}</strong><small>${escapeHTML(caption)}</small></div>
    </a>${markButton(route)}<a class="row-arrow" tabindex="-1" aria-hidden="true" href="${hash(route)}">${icon('ChevronRight', 18)}</a></div>`;
}

function topicPage(key) {
  const [name, symbol, description] = topics[key];
  main.innerHTML = pageHeading(key === 'Library' ? icon(symbol, 32) : pixel(key), name, description) + `<div class="rows">` +
    docs.sections[key].map(id => {
      const doc = docs.pages[id];
      const template = document.createElement('template');
      template.innerHTML = doc.html;
      const subheads = $$('h2', template.content).map(el => el.textContent).slice(0, 3);
      return resultRow('p/' + id, doc.name, subheads.join('  ·  '));
    }).join('') + '</div>';
}

function bookmarks() {
  const rows = [];
  for (const route of saved) {
    const [type, key, anchor] = route.split('/');
    const mod = anchor && docs.modules.find(m => modLink(m) === route);
    if (mod) rows.push(resultRow(route, mod.name, mod.group, 'Boxes'));
    else if (type === 'data' && docs.tables[key]) rows.push(resultRow(route, tableNames[key], key + '.tsv', 'Table2'));
    else if (docs.pages[key]) {
      const page = docs.pages[key];
      rows.push(resultRow(route, page.name, titleOf(page.section)));
    }
  }
  main.innerHTML = pageHeading(icon('Bookmark', 31), labels.saved) +
    (rows.length ? `<div class="rows">${rows.reverse().join('')}</div>` :
      `<div class="empty">${icon('Bookmark', 32)}<h2>Здесь появятся ваши закладки</h2>
      <p>Нажмите на значок закладки в статье, таблице или каталоге модулей.</p>
      <a class="primary" href="#modules">Каталог модулей ${icon('ArrowRight', 17)}</a></div>`);
}

function toggleSave(button) {
  const route = decodeURIComponent(button.dataset.save.slice(1));
  if (saved.has(route)) saved.delete(route);
  else saved.add(route);
  persist('saved', [...saved].join('|'));
  if (current === 'saved') bookmarks();
  else $$('[data-save]', main).filter(b => b.dataset.save === button.dataset.save)
    .forEach(b => { b.outerHTML = markButton(route); });
  $('#nav a[href="#saved"]').outerHTML = navLink('saved', labels.saved, 'Bookmark', saved.size);
}

function searchBox(placeholder) {
  return `<label class="filter">${icon('Search', 18)}<input type="search" autocomplete="off"
    aria-label="${placeholder}" placeholder="${placeholder}"></label>`;
}

const filters = { text: '', group: '', rating: '', reflection: '', sort: '', order: 1 };

function catalog() {
  const groups = [...new Set(docs.modules.map(m => m.group))];
  const options = (key, label, choices) => `<select name="${key}" aria-label="${label}">
    <option value="">${label}</option>${choices.map(([value, name]) =>
      `<option value="${escapeHTML(value)}">${escapeHTML(name)}</option>`).join('')}</select>`;
  main.innerHTML = pageHeading(icon('Boxes', 32), labels.modules) + `
    <div class="filters">
      ${searchBox('Найти модуль')}
      ${options('group', 'Все группы', groups.map(name => [name, name]))}
      ${options('rating', 'Все оценки', [...new Set(docs.modules.map(m => m.rating))].sort().map(n => [n, n + ' из 5']))}
      ${options('reflection', 'Рефлексия', [['yes', 'С рефлексией'], ['no', 'Без рефлексии']])}
    </div>
    <div class="count"><span aria-live="polite"></span><button data-action="reset">Сбросить фильтры</button></div>
    <div class="table-wrap catalog" tabindex="0"><table><thead></thead><tbody></tbody></table></div>`;
  const input = $('.filter input');
  input.value = filters.text;
  input.oninput = () => { filters.text = input.value; updateCatalog(); };
  $$('.filters select').forEach(sel => {
    sel.value = filters[sel.name];
    sel.onchange = () => { filters[sel.name] = sel.value; updateCatalog(); };
  });
  updateCatalog();
}

function updateCatalog() {
  const { text, group, rating, reflection, sort, order } = filters;
  const filtered = docs.modules.filter(m =>
    fold(m.name + ' ' + m.group).includes(fold(text)) &&
    (!group || m.group === group) && (!rating || m.rating === Number(rating)) &&
    (!reflection || m.reflection === (reflection === 'yes')));
  if (sort) filtered.sort((a, b) => order * (sort === 'name'
    ? a.name.localeCompare(b.name, 'ru') : a[sort] - b[sort]));
  $('.count span').textContent = `Показано ${filtered.length} из ${docs.modules.length}`;
  $('.count button').hidden = !(text || group || rating || reflection || sort);
  const columns = { name: 'Модуль', files: 'Файлы', code: 'Строк кода', reflection: 'Рефлексия', rating: 'Оценка' };
  $('.catalog thead').innerHTML = '<tr>' + Object.entries(columns).map(([key, label]) =>
    `<th aria-sort="${sort === key ? (order > 0 ? 'ascending' : 'descending') : 'none'}">
      <button data-sort="${key}">${label}${icon(sort !== key ? 'ArrowDownUp' : order > 0 ? 'ArrowUp' : 'ArrowDown', 14)}</button></th>`
  ).join('') + '<th aria-label="Закладки"></th></tr>';
  $('.catalog tbody').innerHTML = filtered.map(m => `<tr>
    <td><a href="${hash(modLink(m))}">${escapeHTML(m.name)}</a><small>${escapeHTML(m.group)}</small></td>
    <td data-label="Файлы">${m.files}</td><td data-label="Строк кода">${format(m.code)}</td><td data-label="Рефлексия">${m.reflection ? 'Да' : 'Нет'}</td>
    <td><span class="rating r${m.rating}">${m.rating} / 5</span></td><td>${markButton(modLink(m))}</td>
    </tr>`).join('') || '<tr><td colspan="6">Нет подходящих модулей. Измените условия поиска.</td></tr>';
}

function dataIndex() {
  main.innerHTML = pageHeading(icon('Database', 31), labels.data, 'Исходные таблицы аудита можно просматривать и скачивать в формате TSV.') +
    '<div class="rows">' + Object.keys(docs.tables).map(key =>
      resultRow('data/' + key, tableNames[key] || key, key + '.tsv  ·  Строк — ' +
        format(docs.tables[key].trimEnd().split('\n').length - 1), 'Table2')
    ).join('') + '</div>';
}

const dataViews = new Map();
function dataView(key) {
  const [header, ...rows] = docs.tables[key].replace(/\r?\n$/, '').split(/\r?\n/);
  const matrix = key === 'ModuleDependencies';
  const columns = header.split('\t');
  const byName = new Map(docs.modules.map(m => [m.name, modLink(m)]));
  const state = dataViews.get(key) || { page: 0, filter: '', column: 0, top: 0, left: 0 };
  dataViews.set(key, state);
  function cells(line, tag) {
    return line.split('\t').map((s, i) => {
      if (state.column && i && i !== state.column) return '';
      const link = byName.get(s);
      const label = escapeHTML(s);
      const value = link ? `<a href="${hash(link)}">${label}</a>` : label;
      const style = matrix && i && tag === 'td' ? ` class="edge-${s === '1' ? 'yes' : 'no'}"` : '';
      return `<${tag}${style}>${value}</${tag}>`;
    }).join('');
  }
  const pageSize = 50;
  const intro = matrix ? 'Единица означает, что модуль в строке использует код модуля в столбце. Выберите столбец, чтобы проверить связи с одним модулем.' : '';
  main.innerHTML = pageHeading(icon('Table2', 30), tableNames[key] || key, intro) +
    `<div class="filters">${searchBox('Поиск по строкам')}
       ${matrix ? `<select id="target" aria-label="Целевой модуль">
         <option value="0">Все столбцы</option>${columns.slice(1).map((name, i) =>
           `<option value="${i + 1}">${escapeHTML(name)}</option>`).join('')}</select>` : ''}
       <button class="primary" data-action="download">${icon('Download', 17)} Скачать ${key}.tsv</button>
       ${markButton('data/' + key)}
     </div>
     <div class="pager">${tool('prev', 'ChevronLeft', 'Предыдущие строки')}
       <span aria-live="polite"></span>${tool('next', 'ChevronRight', 'Следующие строки')}</div>
     <div class="table-wrap raw" tabindex="0"><table><thead><tr></tr></thead><tbody></tbody></table></div>`;
  const prev = $('[data-action="prev"]');
  const next = $('[data-action="next"]');
  const scroller = $('.raw');
  const field = $('.filter input');
  field.value = state.filter;
  function populate() {
    const needle = fold(state.filter);
    const filtered = needle ? rows.filter(line => fold(line).includes(needle)) : rows;
    const start = state.page * pageSize;
    const end = Math.min(start + pageSize, filtered.length);
    $('.raw thead tr').innerHTML = cells(header, 'th');
    $('.raw tbody').innerHTML = filtered.slice(start, end).map(line => `<tr>${cells(line, 'td')}</tr>`).join('');
    scroller.scrollTo(state.left, state.top);
    $('.pager span').textContent = filtered.length ? `${format(start + 1)}–${format(end)} из ${format(filtered.length)}` : 'Ничего не найдено';
    prev.disabled = !start;
    next.disabled = end >= filtered.length;
  }
  scroller.onscroll = () => {
    state.left = scroller.scrollLeft;
    state.top = scroller.scrollTop;
  };
  prev.onclick = () => { state.page--; state.top = 0; populate(); };
  next.onclick = () => { state.page++; state.top = 0; populate(); };
  if (matrix) {
    const target = $('#target');
    target.value = state.column;
    target.onchange = () => {
      state.column = Number(target.value);
      state.left = 0;
      populate();
    };
  }
  field.oninput = () => {
    state.filter = field.value;
    state.page = state.top = 0;
    populate();
  };
  $('[data-action="download"]').onclick = () => {
    const url = URL.createObjectURL(new Blob([docs.tables[key]], {type: 'text/tab-separated-values;charset=utf-8'}));
    const a = document.createElement('a');
    a.href = url;
    a.download = key + '.tsv';
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 30000);
  };
  populate();
}

let headings = [];
let lastHeading;
function article(key) {
  const page = docs.pages[key];
  const route = 'p/' + key;
  main.innerHTML = `<div class="reader">
    <article>${page.html}</article>
    <aside class="guide">
      <div class="doc-buttons">${markButton(route)}${tool('copy', 'Link2', 'Скопировать ссылку')}</div>
      <details class="toc" open><summary>На этой странице</summary><nav aria-label="Содержание статьи"></nav></details>
    </aside>
  </div>`;
  const article = $('article');
  const toc = $('.toc');
  toc.open = !matchMedia('(max-width: 1150px)').matches;
  const links = $('nav', toc);
  headings = $$('h2, h3', article).map(h => {
    const before = h.previousElementSibling;
    const id = before?.classList.contains('anchor') ? before.id : h.id;
    const href = hash(route + '/' + id);
    const link = document.createElement('a');
    link.href = href;
    link.textContent = h.textContent;
    link.className = h.localName;
    links.append(link);
    const mod = docs.modules.find(m => m.page === key && m.anchor === id);
    if (mod) {
      h.classList.add('module-title');
      h.insertAdjacentHTML('beforeend', markButton(modLink(mod)));
    }
    h.insertAdjacentHTML('beforeend', `<a class="permalink" href="${href}" aria-label="Ссылка на раздел">${icon('Link2', 16)}</a>`);
    return { h, link };
  });
  if (!headings.length) toc.remove();
  for (const figure of $$('figure', article)) {
    const button = tool('zoom', 'Maximize2', 'Развернуть схему');
    figure.insertAdjacentHTML('afterbegin', button);
    $('button', figure).onclick = () => {
      const canvas = $('#canvas');
      const svg = $('svg', figure).cloneNode(true);
      canvas.replaceChildren(svg);
      $('#drawing').showModal();
      let width = Math.min(svg.viewBox.baseVal.width * 1.5, canvas.clientWidth - 10);
      const zoom = scale => {
        width = Math.min(5000, Math.max(220, width * scale));
        svg.style.width = width + 'px';
      };
      zoom(1);
      $('[data-action="shrink"]').onclick = () => zoom(0.8);
      $('[data-action="grow"]').onclick = () => zoom(1.25);
    };
  }
  const names = Object.keys(docs.pages);
  const i = names.indexOf(key);
  const step = (id, label, symbol) => id ? `<a href="#p/${id}">${icon(symbol, 17)}<div>
    <small>${label}</small>${escapeHTML(docs.pages[id].name)}</div></a>` : '<span></span>';
  article.insertAdjacentHTML('beforeend', `<div class="article-end">
    ${step(names[i - 1], 'Назад', 'ArrowLeft')}${step(names[i + 1], 'Дальше', 'ArrowRight')}</div>`);
}

function scrollUpdate() {
  $('.to-top').hidden = scrollY < 450;
  if (!headings.length) return;
  const active = headings.findLast(item => item.h.getBoundingClientRect().top <= 130);
  if (active === lastHeading) return;
  lastHeading?.link.removeAttribute('aria-current');
  lastHeading = active;
  if (!active) return;
  active.link.setAttribute('aria-current', 'location');
  const nav = active.link.parentNode;
  if (nav && nav.scrollHeight > nav.clientHeight) {
    const top = active.link.getBoundingClientRect().top - nav.getBoundingClientRect().top;
    if (top < 0 || top + active.link.offsetHeight > nav.clientHeight) nav.scrollTop += top - 40;
  }
}

function jump(anchor) {
  if (!anchor) return scrollTo(0, 0);
  let element = document.getElementById(anchor);
  if (!element || !element.closest('article')) return scrollTo(0, 0);
  const details = element.closest('details');
  if (details) details.open = true;
  if (element.classList.contains('anchor') && element.nextElementSibling) element = element.nextElementSibling;
  element = element.closest('tr') || element;
  element.scrollIntoView({ block: 'start', inline: 'nearest' });
  element.classList.remove('target');
  requestAnimationFrame(() => element.classList.add('target'));
}

function lookupItems() {
  const items = Object.keys(docs.sections).map(key =>
    ({ name: titleOf(key), caption: 'Раздел', route: 'section/' + key, symbol: topics[key][1] }));
  for (const [id, page] of Object.entries(docs.pages)) {
    items.push({ name: page.name, caption: titleOf(page.section), route: 'p/' + id, symbol: 'FileText' });
  }
  for (const m of docs.modules) items.push({ name: m.name, caption: 'Модуль · ' + m.group, route: modLink(m), symbol: 'Boxes' });
  for (const id of Object.keys(docs.tables)) {
    items.push({ name: tableNames[id] || id, caption: id + '.tsv', route: 'data/' + id, symbol: 'Table2' });
  }
  for (const [id, page] of Object.entries(docs.pages)) {
    const template = document.createElement('template');
    template.innerHTML = page.html;
    for (const block of $$('h1,h2,h3,p,tbody tr,li,pre', template.content)) {
      if (!block.id) continue;
      const name = block.textContent.replace(/\s+/g, ' ').trim();
      if (name.length && name !== page.name) {
        items.push({name, caption: page.name, route: 'p/' + id + '/' + block.id,
          symbol: block.localName === 'tr' ? 'Table2' : 'FileText', body: !block.matches('h1,h2,h3')});
      }
    }
  }
  return items.map(item => ({...item, text: fold(item.name + (item.symbol === 'Table2' ? ' ' + item.caption : ''))}));
}

let searchItems;
let selected = 0;
function selectResult(index) {
  const results = $$('#results a');
  if (!results.length) return;
  results[selected]?.classList.remove('chosen');
  selected = (index + results.length) % results.length;
  results[selected].classList.add('chosen');
  results[selected].scrollIntoView({block: 'nearest'});
}

function search() {
  const q = fold(query.value);
  const results = $('#results');
  let matches;
  if (!q) {
    matches = ['README', 'Map2D', 'Map3D', 'Minimap', 'CriticalIssues', 'TestMatrix'].map(id =>
      ({ name: docs.pages[id].name, caption: titleOf(docs.pages[id].section), route: 'p/' + id, symbol: 'FileText' }));
  } else {
    searchItems ??= lookupItems();
    matches = searchItems.filter(item => item.text.includes(q));
    const rank = item => (item.body ? 10 : 0) + (item.text.startsWith(q) ? 0 : 1);
    matches.sort((a, b) => rank(a) - rank(b));
  }
  const render = item => {
    const i = q ? fold(item.name).indexOf(q) : -1;
    const start = i > 50 ? i - 42 : 0;
    const text = start ? '…' + item.name.slice(start) : item.name;
    const at = i - start + Number(start > 0);
    const name = i < 0 ? escapeHTML(text) : escapeHTML(text.slice(0, at)) +
      '<mark>' + escapeHTML(text.slice(at, at + q.length)) + '</mark>' + escapeHTML(text.slice(at + q.length));
    return `<a href="${hash(item.route)}">${icon(item.symbol, 18)}
      <div><small>${escapeHTML(item.caption)}</small><span>${name}</span></div>${icon('CornerDownLeft', 16)}</a>`;
  };
  results.innerHTML = `<div class="result-caption" role="status">${q ? 'Найдено совпадений — ' + format(matches.length) : 'Быстрый доступ'}</div>`;
  if (!matches.length) results.insertAdjacentHTML('beforeend', '<p>Попробуйте другое слово или название класса.</p>');
  let end = 0;
  const more = document.createElement('button');
  more.textContent = 'Показать ещё';
  more.onclick = () => {
    more.remove();
    results.insertAdjacentHTML('beforeend', matches.slice(end, end + 50).map(render).join(''));
    end += 50;
    if (end < matches.length) results.append(more);
  };
  more.onclick();
  results.scrollTop = 0;
  selected = 0;
  results.querySelector('a')?.classList.add('chosen');
}

function openSearch() {
  closeMenu();
  query.value = '';
  search();
  modal.showModal();
  query.focus();
}

query.oninput = search;
query.onkeydown = event => {
  if (event.key === 'Escape') {
    event.preventDefault();
    modal.close();
  }
  if (event.key === 'Enter') $('#results .chosen')?.click();
  if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
    event.preventDefault();
    selectResult(selected + (event.key === 'ArrowDown' ? 1 : -1));
  }
};

function setMenu(visible) {
  document.body.classList.toggle('menu-open', visible);
  $('#shade').hidden = !visible;
  $('#sidebar').inert = mobile.matches && !visible;
  $('[data-action="menu"]').setAttribute('aria-expanded', visible);
  main.inert = visible;
  $('.topbar').inert = visible;
  if (visible) $('[data-action="close"]').focus();
}
function closeMenu() { setMenu(false); }

function routeName() {
  try { return decodeURIComponent(location.hash.slice(1)) || 'home'; }
  catch { return 'unknown'; }
}

let scrollPositions = new Map();
history.scrollRestoration = 'manual';
function navigate(back = false) {
  const route = routeName();
  const [kind, key, anchor] = route.split('/');
  const prev = current;
  if (prev) scrollPositions.set(prev, window.scrollY);
  current = route;
  closeMenu();
  modal.close();
  $('#drawing').close();
  let section = '';
  let title = labels[kind];
  if (kind === 'p' && Object.hasOwn(docs.pages, key)) {
    const page = docs.pages[key];
    section = page.section;
    crumbs(page.name, section && titleOf(section), 'section/' + section);
    if (!prev || prev.split('/').slice(0, 2).join('/') !== 'p/' + key) article(key);
  } else {
    headings = [];
    lastHeading = null;
    if (kind === 'home') overview();
    else if (kind === 'section' && Object.hasOwn(docs.sections, key)) {
      section = key;
      title = titleOf(key);
      topicPage(key);
    } else if (kind === 'modules') catalog();
    else if (kind === 'saved') bookmarks();
    else if (kind === 'data' && Object.hasOwn(docs.tables, key)) {
      title = tableNames[key] || key;
      dataView(key);
    } else if (kind === 'data') dataIndex();
    else {
      title = 'Страница не найдена';
      main.innerHTML = pageHeading(icon('CircleAlert', 32), title) + '<a href="#home" class="primary">Вернуться к обзору</a>';
    }
    crumbs(title, kind === 'data' && key ? labels.data : '', 'data');
  }
  navigation(section);
  main.focus({preventScroll: true});
  if (back && scrollPositions.has(route)) scrollTo(0, scrollPositions.get(route));
  else jump(kind === 'p' ? anchor : '');
  scrollUpdate();
}

document.addEventListener('click', event => {
  const el = event.target.closest('button,a,dialog,#shade');
  if (!el) return;
  if (el.id === 'shade') return closeMenu();
  if (event.target === el && el.localName === 'dialog') {
    const b = el.getBoundingClientRect();
    if (event.clientX < b.left || event.clientX > b.right || event.clientY < b.top || event.clientY > b.bottom) el.close();
    return;
  }
  if (el.matches('a[href^="#"]') && !(event.ctrlKey || event.metaKey || event.altKey || event.shiftKey)) {
    event.preventDefault();
    if (el.matches('.skip')) return main.focus();
    if (el.closest('.toc') && matchMedia('(max-width: 1150px)').matches) $('.toc').open = false;
    const target = el.getAttribute('href');
    if (decodeURIComponent(target.slice(1)) !== current) history.pushState(null, '', target);
    navigate();
    return;
  }
  if (el.dataset.group) {
    const key = el.dataset.group;
    if (expanded.has(key)) expanded.delete(key);
    else expanded.add(key);
    el.setAttribute('aria-expanded', expanded.has(key));
    $('#group-' + key).hidden = !expanded.has(key);
  }
  if (el.dataset.save) toggleSave(el);
  if (el.dataset.sort) {
    const key = el.dataset.sort;
    filters.order = filters.sort === key ? -filters.order : key === 'name' ? 1 : -1;
    filters.sort = key;
    updateCatalog();
  }
  switch (el.dataset.action) {
    case 'menu': setMenu(true); break;
    case 'close': closeMenu(); break;
    case 'theme': {
      const root = document.documentElement;
      root.dataset.theme = root.dataset.theme === 'dark' ? 'light' : 'dark';
      persist('theme', root.dataset.theme);
      themeButton();
      break;
    }
    case 'list':
    case 'grid': setLayout(el.dataset.action); persist('layout', layout); break;
    case 'up': scrollTo(0, 0); break;
    case 'dismiss': el.closest('dialog').close(); break;
    case 'search': openSearch(); break;
    case 'reset': Object.keys(filters).forEach(key => { filters[key] = key === 'order' ? 1 : ''; }); catalog(); break;
    case 'copy':
      if (!navigator.clipboard) window.prompt('Ссылка на страницу', location.href);
      else navigator.clipboard.writeText(location.href).then(() => notify('Ссылка скопирована'))
        .catch(() => window.prompt('Ссылка на страницу', location.href));
      break;
  }
});

document.addEventListener('keydown', event => {
  if (docs && (event.ctrlKey || event.metaKey) && event.code === 'KeyK') {
    event.preventDefault();
    if (!modal.open) openSearch();
    else query.select();
  }
  if (event.key === 'Escape' && document.body.classList.contains('menu-open')) closeMenu();
});

async function start() {
  for (const el of $$('[data-icon]')) el.innerHTML = icon(el.dataset.icon);
  if (/Mac|iPhone|iPad/.test(navigator.platform)) $('.search-trigger kbd').textContent = '⌘ K';
  themeButton();
  const bytes = Uint8Array.from(atob(window.docsArchive), char => char.charCodeAt(0));
  const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'));
  docs = await new Response(stream).json();
  window.docsArchive = null;
  window.addEventListener('popstate', () => navigate(true));
  window.addEventListener('scroll', scrollUpdate, { passive: true });
  mobile.addEventListener('change', closeMenu);
  await document.fonts.ready;
  navigate();
}

start().catch(error => {
  console.error(error);
  main.innerHTML = '<div class="empty"><h2>Не удалось открыть документацию</h2><p>Используйте актуальную версию браузера. Проверьте, что файл content.js находится рядом с index.html.</p></div>';
});
