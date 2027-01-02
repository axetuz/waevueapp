// A location: which of its servers is taken, and what is known about each of them.

import { $, current, currentPage, el, flag, icon, invoke, onPage, onView, show, update } from './state.js';

const WORDS = {
  vless: 'VLESS', vmess: 'VMess', trojan: 'Trojan', shadowsocks: 'Shadowsocks', hysteria: 'Hysteria2',
  tcp: 'TCP', ws: 'WebSocket', grpc: 'gRPC', xhttp: 'XHTTP', httpupgrade: 'HTTPUpgrade', kcp: 'mKCP',
  tls: 'TLS', reality: 'REALITY',
};

/** "VLESS · XHTTP · REALITY" */
function method([protocol, network, security]) {
  // Hysteria is both the protocol and the transport.
  const words = [protocol, network !== protocol && network, security !== 'none' && security];
  return words.filter(Boolean).map((word) => WORDS[word] ?? word).join(' · ');
}

let name = null;
let drawn = '';

export function openLocation(next) {
  [name, drawn] = [next, ''];
  $('location-status').textContent = '';
  show('location');
}

const fact = (title, value, kind = '') => el('div', {}, el('dt', { textContent: title }), el('dd', { textContent: value, className: kind }));

/** What the last check has found. What it said before stays until there is something new. */
function facts({ ping, found, inspecting }) {
  const ms = ping ?? found?.ms;
  const wait = inspecting && !found ? 'Проверяем…' : '—';
  const alive = found?.ms > 0;
  return el('dl', { className: 'known' },
    fact('Пинг', ms == null ? wait : ms > 0 ? `${ms} мс` : 'Нет ответа', ms > 0 && ms < 150 ? 'good' : ''),
    fact('IPv6', alive ? found.ipv6 ? 'Есть' : 'Нет' : wait, alive && found.ipv6 ? 'good' : ''),
    fact('Адрес для сайтов', alive ? found.ip ? `${flag(found.country)} ${found.ip}` : 'Не определён' : wait));
}

function line({ id, title, note, chosen, disabled = false, running = false, single = false }, ...rest) {
  return el(single ? 'div' : 'label', { className: 'node' },
    !single && el('input', { type: 'radio', name: 'node', value: id, checked: chosen, disabled, onchange: () => choose(id) }),
    el('span', {}, el('b', {}, title, running && el('em', { textContent: 'Подключён' })), el('small', { textContent: note })), ...rest);
}

async function choose(id) {
  const status = $('location-status');
  status.textContent = '';
  const done = invoke('choose_node', { name, node: id || null });
  setTimeout(update, 50);
  try {
    await done;
  } catch (error) {
    status.textContent = String(error);
  }
  // Also after a failure: the page shows the choice that holds.
  drawn = '';
  await update();
}

async function inspect() {
  const status = $('location-status');
  status.textContent = '';
  const done = invoke('inspect', { name });
  setTimeout(update, 50);
  try {
    await done;
  } catch (error) {
    status.textContent = String(error);
  }
  await update();
}

function draw(view) {
  const location = view.servers.find((server) => server.name === name);
  if (!location || view.preview) return show('home');
  const { nodes, node: chosen } = location;
  const single = nodes.length < 2;
  const busy = nodes.some((node) => node.inspecting);
  const through = view.status.server?.name === name ? view.status.server.node : null;
  const step = view.step ?? '';
  const next = JSON.stringify([location, through, step, view.settings.ipv6]);
  if (next === drawn) return;
  drawn = next;
  $('location-title').textContent = `${flag(location.code)} ${name}`;
  $('location-note').textContent = step || (single ? 'В этой локации один сервер.'
    : 'Выбранный сервер работает и в обычном подключении, и в мультикаскаде.');
  $('location-six').textContent = view.settings.ipv6 === 'off' ? ' Сейчас он выключен в «Настройки → Сеть».' : '';
  $('location-check').disabled = busy || nodes.every((node) => node.refused);
  $('location-check').replaceChildren(icon('pulse'), busy ? 'Проверяем…' : 'Проверить');
  const focused = document.activeElement?.name === 'node' ? document.activeElement.value : null;
  const rows = nodes.map((node, i) => line({
    id: node.id, title: single ? 'Сервер' : `Сервер ${i + 1}`, single, chosen: node.id === chosen, disabled: node.refused, running: node.id === through,
    note: node.refused ? `${method(node.method)}. Не поддерживается ядром` : method(node.method),
  }, facts(node)));
  if (!single) rows.unshift(line({ id: '', title: 'Автоматически', note: 'Самый быстрый сервер локации на момент подключения', chosen: chosen == null }));
  $('nodes').replaceChildren(...rows);
  if (focused != null) [...$('nodes').querySelectorAll('input')].find((input) => input.value === focused)?.focus();
}

$('location-check').addEventListener('click', inspect);
onView((view) => { if (currentPage() === 'location') draw(view); });
onPage((page, changed) => {
  if (page !== 'location' || !changed) return;
  draw(current());
  // By itself only when the service is there: to start it, the system asks for the rights.
  if (!current().trouble) inspect();
});
