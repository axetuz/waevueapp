// The programs whose connections go through the tunnel, and what the user decides for each of them.

import {
  $, act, ask, bytes, count, current, currentPage, duration, el, icon, iconButton, invoke, menuItem, onPage, onView, openMenu,
  plural, show, speed, update,
} from './state.js';
import { suggest } from './routing.js';

const COLUMNS = [
  ['name', 'Приложение'], ['route', 'Маршрут'], ['down', 'Скачивание'], ['up', 'Загрузка'], ['traffic', 'Трафик'], ['open', 'Соед.'],
];
const ROUTES = ['Через VPN', 'Напрямую', 'Заблокировано'];
/** What the user may decide: the value of the rule, the item of the menu, the words in the list. */
const CHOICES = [
  ['', 'Как по правилам', ''], ['vpn', 'Через VPN', 'Всегда через VPN'],
  ['direct', 'Напрямую, без VPN', 'Всегда напрямую'], ['block', 'Заблокировать', 'Заблокировано'],
];

let list = [];
let order = { key: 'traffic', back: true };
/** The program whose connections are on the right. */
let opened = null;
/** Draws the numbers of the open menu again. */
let refreshMenu = null;
const rows = new Map(), pictures = new Map();

const key = (id) => current()?.system === 'windows' ? id.toLowerCase() : id;
const ruleOf = (id) => current().settings.apps.find((rule) => key(rule.app) === key(id)) ?? { app: id, route: '', down: 0, up: 0 };
const isOn = () => current()?.status.phase === 'on';

/** The words for where the traffic goes: what was decided, or else what has happened. */
function routeOf(app) {
  const rule = ruleOf(app.id);
  if (rule.route) return CHOICES.find(([value]) => value === rule.route)[2];
  if (app.idle) return '';
  const [vpn, direct] = app.routes.map(([down, up]) => down + up > 0);
  return vpn && direct ? 'VPN и напрямую' : vpn ? 'Через VPN' : direct ? 'Напрямую' : app.blocked ? 'Заблокировано' : '';
}

function limitOf(id) {
  const { down, up } = ruleOf(id);
  return [down && `↓ до ${speed(down)}`, up && `↑ до ${speed(up)}`].filter(Boolean).join('  ');
}

/** The picture of a program, or the first letter of its name until that comes. */
function picture(box, app) {
  if (box.dataset.app === app.id) return;
  box.dataset.app = app.id;
  box.replaceChildren(app.name.slice(0, 1).toUpperCase());
  if (!pictures.has(app.id)) pictures.set(app.id, invoke('app_icon', { id: app.id }).catch(() => null));
  pictures.get(app.id).then((source) => {
    if (source && box.dataset.app === app.id) box.replaceChildren(el('img', { src: source, alt: '' }));
  });
}

// --- The list

const value = {
  name: (app) => app.name.toLocaleLowerCase('ru'), route: routeOf, down: (app) => app.speed?.[0] ?? 0, up: (app) => app.speed?.[1] ?? 0,
  traffic: (app) => (app.down ?? 0) + (app.up ?? 0), open: (app) => app.open ?? 0,
};

function row(app) {
  const more = iconButton('more', 'Управление', (event) => { event.stopPropagation(); menu(app.id, event.clientX, event.clientY); });
  const cells = COLUMNS.map(([name]) => el('span', { className: name }));
  const face = el('span', { className: 'app-icon' });
  const [title, note] = [el('b'), el('small')];
  cells[0].append(face, el('span', {}, title, note));
  const line = el('div', { className: 'app-row', role: 'option', tabIndex: 0, title: app.id }, ...cells, more);
  line.addEventListener('click', () => open(app.id));
  line.addEventListener('contextmenu', (event) => {
    event.preventDefault();
    // From the keyboard there is no point: the menu comes next to the line.
    const frame = line.getBoundingClientRect();
    menu(app.id, event.clientX || frame.left + 60, event.clientY || frame.bottom);
  });
  line.addEventListener('keydown', (event) => {
    if (event.target !== line) return;
    if (event.key === 'Enter') open(app.id);
    const next = event.key === 'ArrowDown' ? line.nextElementSibling : event.key === 'ArrowUp' ? line.previousElementSibling : null;
    if (next) { event.preventDefault(); next.focus(); }
  });
  return Object.assign(line, {
    draw(app) {
      picture(face, app);
      title.textContent = app.name;
      note.textContent = [app.idle || !app.open ? 'нет соединений' : '', limitOf(app.id)].filter(Boolean).join(' · ');
      const texts = [null, routeOf(app), app.idle ? '' : speed(app.speed[0]), app.idle ? '' : speed(app.speed[1]), app.idle ? '' : bytes(app.down + app.up), app.idle ? '' : count(app.open)];
      texts.forEach((text, i) => { if (text != null) cells[i].textContent = text; });
      cells[1].classList.toggle('stopped', texts[1] === 'Заблокировано');
      for (const i of [2, 3]) cells[i].classList.toggle('quiet', !app.speed?.[i - 2]);
      line.setAttribute('aria-selected', String(app.id === opened));
      line.classList.toggle('idle', Boolean(app.idle || !app.open));
    },
  });
}

function draw() {
  const search = $('apps-search').value.trim().toLocaleLowerCase('ru');
  const shown = list.filter((app) => `${app.name}\n${app.id}`.toLocaleLowerCase('ru').includes(search));
  const by = value[order.key];
  shown.sort((a, b) => {
    const [x, y] = [by(a), by(b)];
    return (typeof x === 'string' ? x.localeCompare(y, 'ru') : x - y) * (order.back ? -1 : 1) || a.name.localeCompare(b.name, 'ru');
  });
  const box = $('apps-list');
  for (const [id, line] of rows) if (!shown.some((app) => app.id === id)) { line.remove(); rows.delete(id); }
  // Nothing moves from under the pointer.
  const steady = box.matches(':hover') || box.contains(document.activeElement) || !$('menu').hidden;
  shown.forEach((app, i) => {
    let line = rows.get(app.id);
    if (!line) rows.set(app.id, line = row(app));
    line.draw(app);
    if (!line.isConnected || !steady && box.children[i] !== line) box.insertBefore(line, box.children[i] ?? null);
  });
  $('apps-note').textContent = shown.length ? 'Маршрут и ограничение скорости: правая кнопка мыши.'
    : search ? 'Ничего не найдено.' : isOn() ? 'Соединений ещё не было.' : 'Список появится после подключения.';
}

function head() {
  $('apps-head').replaceChildren(...COLUMNS.map(([name, title]) => {
    const on = order.key === name;
    const button = el('button', {
      type: 'button', className: name, title: name === 'open' ? 'Открытые соединения' : title, 'aria-pressed': String(on),
      onclick: () => { order = { key: name, back: on ? !order.back : name !== 'name' && name !== 'route' }; head(); resort(); },
    }, el('span', { textContent: title }));
    if (on) button.append(icon(order.back ? 'arrow-down' : 'arrow-up'));
    return button;
  }), el('span'));
}
const resort = () => { document.activeElement?.blur(); $('apps-list').replaceChildren(); draw(); };

// --- The menu

const find = (id) => list.find((app) => app.id === id);

function menu(id, x, y) {
  const info = el('div', { className: 'info' });
  const app = find(id);
  if (!app) return;
  refreshMenu = () => {
    const app = find(id);
    if (!app) return;
    const lines = app.idle ? [['Сейчас', 'нет соединений']] : [
      ['Скорость', `↓ ${speed(app.speed[0])}   ↑ ${speed(app.speed[1])}`],
      ['Трафик', `↓ ${bytes(app.down)}   ↑ ${bytes(app.up)}`],
      ...app.routes.flatMap(([down, up], i) => i < 2 && down + up ? [[ROUTES[i], bytes(down + up)]] : []),
      ...(app.blocked ? [['Заблокировано', `${count(app.blocked)} ${plural(app.blocked, 'попытка', 'попытки', 'попыток')}`]] : []),
    ];
    info.replaceChildren(el('b', { textContent: app.name }), ...lines.map(([name, text]) => el('p', {}, el('span', { textContent: name }), text)));
  };
  refreshMenu();
  const { route } = ruleOf(id);
  const busy = isOn() && !app.idle;
  // What belongs to no program that is known cannot be told apart later.
  const rules = id ? [
    ...CHOICES.map(([value, text]) => menuItem('', text, () => choose(id, value), { checked: route === value })),
    el('hr'),
    menuItem('gauge', 'Ограничить скорость…', () => limit(id), { note: limitOf(id) }),
  ] : [];
  const items = [
    info, el('hr'), ...rules,
    menuItem('list', 'Соединения', () => open(id), { note: app.open ? count(app.open) : '' }),
    menuItem('x', 'Закрыть все соединения', () => close(id, 0)),
  ];
  items.at(-1).disabled = !busy || !app.open;
  items.at(-2).disabled = !busy;
  openMenu(x, y, items);
}

async function decide(id, changes) {
  await invoke('set_app_rule', { rule: { ...ruleOf(id), ...changes } });
  await update();
  await read();
}
const choose = (id, route) => decide(id, { route }).catch((error) => { $('apps-note').textContent = String(error); });

const close = (id, connection) => act('close', { id, connection }).then(read);

const UNITS = [['КБ/с', 1024], ['МБ/с', 1024 ** 2]];
function limit(id) {
  const rule = ruleOf(id);
  const line = (title, rate) => {
    const unit = rate && rate < 1024 ** 2 ? 0 : 1;
    const number = el('input', { type: 'text', inputMode: 'decimal', placeholder: 'Без ограничения', value: rate ? String(+(rate / UNITS[unit][1]).toFixed(2)).replace('.', ',') : '', ariaLabel: title });
    const units = el('select', { ariaLabel: `${title}, единицы` }, ...UNITS.map(([text], i) => el('option', { value: i, textContent: text, selected: i === unit })));
    return { number, units, box: el('label', {}, title, el('span', { className: 'rate' }, number, units)) };
  };
  const [down, up] = [line('Скачивание', rule.down), line('Загрузка', rule.up)];
  const both = (number, unit) => () => { for (const side of [down, up]) { side.number.value = number; side.units.value = unit; } };
  const quick = [['Без ограничения', '', 1], ['512 КБ/с', '512', 0], ['1 МБ/с', '1', 1], ['5 МБ/с', '5', 1]]
    .map(([text, number, unit]) => el('button', { type: 'button', className: 'chip', textContent: text, onclick: both(number, unit) }));
  const read = ({ number, units }) => {
    const text = number.value.trim().replace(',', '.');
    if (!text) return 0;
    const rate = Math.round(Number(text) * UNITS[units.value][1]);
    if (!(rate >= 1024 && rate < 2 ** 40)) throw 'Введите скорость числом, не меньше 1 КБ/с';
    return rate;
  };
  return ask({
    title: 'Ограничить скорость', text: find(id)?.name, yes: 'Сохранить',
    body: [el('div', { className: 'chips' }, ...quick), el('div', { className: 'two' }, down.box, up.box)],
    work: () => decide(id, { down: read(down), up: read(up) }),
  });
}

// --- The connections of one program

const lines = new Map();

function open(id) {
  opened = id;
  lines.clear();
  $('drawer-list').replaceChildren();
  $('drawer').hidden = id == null;
  if (id == null) return draw();
  const app = find(id);
  $('drawer-title').textContent = app?.name ?? '';
  picture($('drawer-icon'), app);
  $('drawer-note').textContent = '';
  draw();
  readConnections();
}

function connection(item) {
  const [title, note, numbers, route] = [el('b'), el('small'), el('small', { className: 'numbers' }), el('em')];
  const end = iconButton('x', 'Закрыть соединение', () => close(opened, item.id));
  const line = el('div', { className: 'connection' }, el('div', {}, title, note), route, end, numbers);
  const site = item.host || item.address.replace(/:\d+$/, '').replace(/^\[|\]$/g, '');
  line.addEventListener('contextmenu', (event) => {
    event.preventDefault();
    openMenu(event.clientX, event.clientY, [
      menuItem('routes', 'Создать правило для адреса', () => { show('routing'); suggest(site); }),
      ...(item.ended ? [] : [menuItem('x', 'Закрыть соединение', () => close(opened, item.id))]),
    ]);
  });
  return Object.assign(line, {
    draw(item) {
      title.textContent = item.host || item.address;
      note.textContent = [item.network.toUpperCase(), item.host && item.address, item.ended ? 'закрыто' : duration(item.seconds)].filter(Boolean).join(' · ');
      numbers.hidden = item.route === 2;
      numbers.textContent = item.route === 2 ? '' : `↓ ${item.ended ? '' : `${speed(item.speed[0])}, `}${bytes(item.down)}   ↑ ${item.ended ? '' : `${speed(item.speed[1])}, `}${bytes(item.up)}`;
      route.textContent = ROUTES[item.route];
      route.classList.toggle('stopped', item.route === 2);
      line.classList.toggle('idle', item.ended);
      end.hidden = item.ended;
    },
  });
}

async function readConnections() {
  const id = opened;
  if (id == null) return;
  const items = isOn() ? await invoke('connections', { id }).catch(() => []) : [];
  if (id !== opened) return;
  const box = $('drawer-list');
  const seen = new Set(items.map((item) => item.id));
  for (const [number, line] of lines) if (!seen.has(number)) { line.remove(); lines.delete(number); }
  items.forEach((item, i) => {
    let line = lines.get(item.id);
    if (!line) lines.set(item.id, line = connection(item));
    line.draw(item);
    if (box.children[i] !== line) box.insertBefore(line, box.children[i] ?? null);
  });
  const active = items.filter((item) => !item.ended).length;
  $('drawer-note').textContent = !items.length ? 'Сейчас соединений нет.' : active ? `${count(active)} ${plural(active, 'открыто', 'открыты', 'открыто')}` : 'Открытых соединений нет, ниже недавние.';
}

let reading = false;
async function read() {
  if (reading || currentPage() !== 'apps' || !current()) return;
  reading = true;
  try {
    list = await invoke('apps');
    draw();
    if (!$('menu').hidden) refreshMenu?.();
    if (opened != null) {
      if (find(opened)) await readConnections();
      else open(null);
    }
  } catch (error) {
    $('apps-note').textContent = String(error);
  } finally {
    reading = false;
  }
}

$('apps-search').addEventListener('input', () => { $('apps-list').replaceChildren(); draw(); });
$('drawer-close').addEventListener('click', () => open(null));
$('drawer-menu').addEventListener('click', (event) => menu(opened, event.clientX, event.clientY));
document.addEventListener('keydown', (event) => { if (event.key === 'Escape' && opened != null && $('menu').hidden && !$('dialog').open) open(null); });
onView(read);
onPage((page) => { if (page === 'apps') read(); });
head();
