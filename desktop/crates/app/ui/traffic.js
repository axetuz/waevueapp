// The traffic of the tunnel: the panel under the connection and the page with the charts.

import { $, bytes, count, current, currentPage, duration, el, invoke, onPage, onView, plural, segments, speed } from './state.js';
import { chart } from './chart.js';

/** The service keeps half an hour, so do we. A second is [VPN down, up, direct down, up, blocked down, up, attempts]. */
const KEPT = 1800;
const EMPTY = [0, 0, 0, 0, 0, 0, 0];
let seconds = [], number = 0, total = EMPTY, ending = 0, begun = 0;
let span = 60;

const down = { name: 'скачивание', color: 'down', at: (s) => s[0] + s[2] };
const up = { name: 'загрузка', color: 'up', at: (s) => s[1] + s[3] };
const pair = (first) => [{ ...down, at: (s) => s[first] }, { ...up, at: (s) => s[first + 1] }];
const usual = { format: speed, floor: 10 * 1024 };
const attempts = (n) => `${count(Math.round(n))} ${plural(Math.round(n), 'попытка', 'попытки', 'попыток')}`;

const spark = chart($('spark'), { series: [down, up], ...usual, bare: true });
const charts = [
  chart($('chart-speed'), { series: [down, up], ...usual }),
  chart($('chart-proxy'), { series: pair(0), ...usual }),
  chart($('chart-direct'), { series: pair(2), ...usual }),
  chart($('chart-block'), { series: [{ name: 'заблокировано', color: 'blocked', at: (s) => s[6] }], format: attempts, base: 10, sum: true, floor: 4 }),
];

async function read() {
  const { status } = current();
  if (status.phase !== 'on' || status.foreign) return draw();
  // Another tunnel, or the computer has slept: everything is asked for again.
  const start = Date.now() / 1000 - status.uptime;
  if (Math.abs(start - begun) > 5) [seconds, number, total, begun] = [[], 0, EMPTY, start];
  try {
    const answer = await invoke('traffic', { after: number });
    const gap = answer.seq - number !== answer.samples.length;
    seconds = (gap ? answer.samples : seconds.concat(answer.samples)).slice(-KEPT);
    if (answer.seq !== number) ending = Date.now();
    [number, total] = [answer.seq, answer.total];
  } catch { /* the core is being started again */ }
  draw();
}

function draw() {
  const { status } = current();
  const on = status.phase === 'on';
  const now = on && seconds.at(-1) || EMPTY;
  if (currentPage() === 'home') {
    const [fast, slow] = [speed(down.at(now)), speed(up.at(now))];
    $('down-speed').textContent = fast;
    $('up-speed').textContent = slow;
    $('traffic-brief').textContent = on ? `↓ ${fast}   ↑ ${slow}   ${duration(status.uptime)}` : '';
    spark(on ? seconds : [], number, 60, ending);
    return;
  }
  if (currentPage() !== 'stats') return;
  $('stats-note').textContent = on ? '' : seconds.length ? 'VPN выключен. Показаны данные последнего подключения.' : 'Графики появятся после подключения.';
  $('stats-note').hidden = on;
  $('legend-down').textContent = speed(down.at(now));
  $('legend-up').textContent = speed(up.at(now));
  for (const set of charts) set(seconds, number, span, ending);
  $('total-proxy').textContent = bytes(total[0] + total[1]);
  $('total-direct').textContent = bytes(total[2] + total[3]);
  $('total-block').textContent = `${count(total[6])} ${plural(total[6], 'раз', 'раза', 'раз')}`;
  const names = ['Через VPN', 'Напрямую', 'Заблокировано'];
  $('routes-table').replaceChildren(...names.map((name, i) => {
    const cells = [bytes(total[i * 2]), bytes(total[i * 2 + 1]), speed(now[i * 2]), speed(now[i * 2 + 1])];
    return el('tr', {}, el('th', { scope: 'row', textContent: name }), ...cells.map((text) => el('td', { textContent: text })));
  }));
  const describe = (id, name, first) => {
    $(id).ariaLabel = `${name}: скачивание ${speed(now[first])}, загрузка ${speed(now[first + 1])}. Стрелками можно пройти по времени.`;
  };
  describe('chart-proxy', 'Через VPN', 0);
  describe('chart-direct', 'Напрямую', 2);
  $('chart-speed').ariaLabel = `Скорость: скачивание ${speed(down.at(now))}, загрузка ${speed(up.at(now))}. Стрелками можно пройти по времени.`;
  $('chart-block').ariaLabel = `Заблокировано: ${attempts(total[6])}. Стрелками можно пройти по времени.`;
}

const choose = segments($('span'), 'span', (value) => { span = Number(value); draw(); });
choose(String(span));

let reading = false;
async function turn() {
  if (reading || !current() || !['home', 'stats'].includes(currentPage())) return;
  reading = true;
  await read();
  reading = false;
}
onView(turn);
onPage(turn);

// --- The panel under the connection

onView(({ status, account, signed_in: signedIn }) => {
  $('down').textContent = bytes(status.down);
  $('up').textContent = bytes(status.up);
  $('uptime').textContent = duration(status.uptime);
  $('usage').hidden = !signedIn;
  const { used, limit } = account ?? {};
  const spent = (used ?? 0) + status.down + status.up;
  $('usage-title').textContent = limit > 0 ? 'Осталось в подписке' : 'Трафик подписки';
  $('usage-text').textContent = used == null ? '-' : limit > 0 ? `${bytes(Math.max(0, limit - spent))} из ${bytes(limit)}` : `${bytes(spent)}, безлимит`;
  $('usage-bar').value = used == null ? 0 : limit > 0 ? Math.max(0, 1 - spent / limit) : 1;
});
