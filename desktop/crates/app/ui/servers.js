// The servers next to the connection, and the chain of several of them.

import { $, act, ask, current, currentPage, el, flag, icon, iconButton, invoke, onPage, onView, parts, plural, show, update } from './state.js';
import { openLocation } from './location.js';

function row({ name, picture, title, note, ms, on, disabled, choose }) {
  const ping = el('em', { textContent: ms == null ? '' : ms > 0 ? `${ms} мс` : 'нет ответа', className: ms > 0 ? ms < 150 ? 'good' : '' : 'bad' });
  return el('button', { className: 'server', type: 'button', role: 'radio', 'data-server': name, 'aria-checked': String(on), disabled, onclick: choose },
    el('i', {}, picture), el('span', {}, title, note && el('small', { textContent: note })), ping);
}

/** The flags of a chain. Of a long one only the ends. */
function path(names) {
  const flags = names.map((name) => flag(current().servers.find((server) => server.name === name)?.code ?? ''));
  return (flags.length > 5 ? [flags[0], `+${flags.length - 2}`, flags.at(-1)] : flags).join(' → ');
}

/** The city, and which of the servers of the location is taken when there are several. */
function about({ name, refused, node, nodes }) {
  if (refused) return 'Не поддерживается ядром';
  const servers = nodes.length < 2 ? '' : node == null
    ? `${nodes.length}\u00a0${plural(nodes.length, 'сервер', 'сервера', 'серверов')}` : `сервер\u00a0${nodes.findIndex(({ id }) => id === node) + 1}`;
  return [parts(name)[1], servers].filter(Boolean).join(' · ');
}

let drawn = '';
onView(({ servers, settings, preview, loading, measuring, chain_ping: chainPing }) => {
  $('refresh').disabled = loading;
  $('refresh').classList.toggle('busy', loading);
  $('measure').disabled = measuring || preview || !servers.length;
  $('servers-note').textContent = preview ? servers.length ? 'Войдите, чтобы подключиться.' : '' : measuring ? 'Измеряем пинг…' : '';
  $('chain-new').hidden = preview || settings.chain.length > 1 || servers.filter((server) => !server.refused).length < 2;
  // Only when something has changed: the focus and the scroll position stay.
  const next = JSON.stringify([servers, settings.server, settings.chain, settings.chained, chainPing, preview]);
  if (next === drawn) return;
  drawn = next;
  const focused = document.activeElement?.dataset.server;
  const rows = servers.map((server) => {
    const line = row({
      name: server.name, picture: flag(server.code), title: parts(server.name)[0], note: about(server), ms: server.ping,
      on: !preview && !settings.chained && server.name === settings.server, disabled: preview || server.refused,
      choose: () => act('select', { name: server.name }),
    });
    if (preview) return line;
    line.title = server.name;
    return el('div', { className: 'with-edit' }, line, iconButton('settings', `Настроить: ${server.name}`, () => openLocation(server.name)));
  });
  if (!preview && servers.length) {
    if (settings.chain.length > 1) {
      const chain = row({ name: '\n', picture: icon('chain'), title: 'Мультикаскад', note: path(settings.chain), ms: chainPing, on: settings.chained, choose: () => act('choose_chain') });
      rows.unshift(el('div', { className: 'with-edit' }, chain, iconButton('pencil', 'Изменить мультикаскад', () => show('chain'))));
    }
    rows.unshift(row({
      name: '', picture: icon('zap'), title: 'Автоматически', note: 'Самый быстрый сервер',
      on: settings.server == null && !settings.chained, choose: () => act('select', { name: null }),
    }));
  }
  $('servers').replaceChildren(...rows);
  if (focused != null) [...$('servers').querySelectorAll('.server')].find((button) => button.dataset.server === focused)?.focus();
});
$('refresh').addEventListener('click', () => act('refresh'));
$('measure').addEventListener('click', () => act('measure'));
$('chain-new').addEventListener('click', () => show('chain'));

// --- The chain

const LIMIT = 32;
let hops = [];

const swap = (i, k) => { [hops[i], hops[k]] = [hops[k], hops[i]]; drawChain(); };

function drawChain(focus) {
  const { servers, settings } = current();
  const known = new Map(servers.map((server) => [server.name, server]));
  $('hops').replaceChildren(...hops.map((name, i) => {
    const server = known.get(name);
    const role = i === 0 ? 'Вход' : i === hops.length - 1 ? 'Выход' : `Узел ${i + 1}`;
    const [up, down] = [iconButton('arrow-up', `Выше: ${name}`, () => swap(i, i - 1)), iconButton('arrow-down', `Ниже: ${name}`, () => swap(i, i + 1))];
    up.disabled = i === 0;
    down.disabled = i === hops.length - 1;
    const line = el('li', { className: 'hop', draggable: true },
      el('i', { textContent: server ? flag(server.code) : '⚠' }),
      el('span', {}, el('small', { textContent: role }), name, (!server || server.refused) && el('small', { className: 'warning', textContent: server ? 'Не поддерживается ядром' : 'Больше нет в подписке' })),
      up, down, iconButton('x', `Убрать: ${name}`, () => { hops.splice(i, 1); drawChain(); }));
    line.addEventListener('dragstart', (event) => { event.dataTransfer.setData('text/plain', String(i)); event.dataTransfer.effectAllowed = 'move'; });
    line.addEventListener('dragover', (event) => { event.preventDefault(); line.classList.add('over'); });
    line.addEventListener('dragleave', () => line.classList.remove('over'));
    line.addEventListener('drop', (event) => {
      event.preventDefault();
      const from = Number(event.dataTransfer.getData('text/plain'));
      if (!Number.isInteger(from) || from >= hops.length) return drawChain();
      hops.splice(i, 0, ...hops.splice(from, 1));
      drawChain();
    });
    return line;
  }));
  if (!hops.length) $('hops').append(el('p', { className: 'hint', textContent: 'Добавьте серверы из списка справа.' }));
  const rest = servers.filter((server) => !hops.includes(server.name) && !server.refused);
  $('hop-options').replaceChildren(...rest.map((server) => {
    const [country, city] = parts(server.name);
    const button = row({ name: server.name, picture: flag(server.code), title: country, note: city, ms: server.ping, on: false, disabled: hops.length >= LIMIT, choose: () => { hops.push(server.name); drawChain(true); } });
    button.removeAttribute('role');
    button.removeAttribute('aria-checked');
    button.append(icon('plus'));
    return button;
  }));
  if (!rest.length) $('hop-options').append(el('p', { className: 'hint', textContent: 'Все серверы уже в цепочке.' }));
  $('chain-save').disabled = hops.length < 2 || hops.some((name) => !known.has(name) || known.get(name).refused);
  $('chain-delete').hidden = settings.chain.length < 2;
  $('chain-status').textContent = hops.length === 1 ? 'Выберите минимум два сервера.' : '';
  if (focus) $('hop-options').querySelector('button')?.focus();
}

$('chain-save').addEventListener('click', async () => {
  const button = $('chain-save');
  button.disabled = true;
  try {
    // The answer comes when a running tunnel has gone over; the first page shows how it goes.
    const done = invoke('set_chain', { names: hops });
    const quick = await Promise.race([done.then(() => true), new Promise((resolve) => setTimeout(resolve, 600))]);
    if (!quick) done.catch(() => {}).then(update);
    await update();
    show('home');
  } catch (error) {
    $('chain-status').textContent = String(error);
  } finally {
    button.disabled = false;
  }
});
$('chain-delete').addEventListener('click', async () => {
  const active = current().settings.chained && current().status.phase === 'on';
  const done = await ask({
    title: 'Удалить мультикаскад?', yes: 'Удалить',
    text: active ? 'VPN будет отключён. Серверы останутся в подписке.' : 'Серверы останутся в подписке.',
    work: () => invoke('delete_chain'),
  });
  if (!done) return;
  await update();
  show('home');
});
onPage((page, changed) => {
  if (page !== 'chain' || !current() || !changed) return;
  hops = [...current().settings.chain];
  drawChain();
});
onView(() => { if (currentPage() === 'chain' && !$('hop-options').childElementCount) drawChain(); });
