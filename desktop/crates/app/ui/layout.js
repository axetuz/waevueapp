// The sidebar and the panels of the first page: their sizes, and which of them are folded.

import { $, all, onPage } from './state.js';

const KEY = 'layout';
const START = { side: true, servers: 286, serversOpen: true, traffic: 176, trafficOpen: true };
const LIMITS = { servers: [220, 460], traffic: [132, 340] };
/** What the connection itself needs, so that no panel pushes it off the window. */
const REST = { servers: 330, traffic: 270 };

let layout = { ...START };
try { layout = { ...START, ...JSON.parse(localStorage.getItem(KEY)) }; } catch { /* the usual sizes */ }

const home = document.querySelector('[data-page="home"]');

function limit(name) {
  const [low, high] = LIMITS[name];
  const room = name === 'servers' ? home.clientWidth : home.clientHeight;
  return [low, Math.max(low, Math.min(high, room ? room - REST[name] : high))];
}

function draw() {
  document.body.classList.toggle('narrow', !layout.side);
  const side = $('side');
  side.title = side.ariaLabel = layout.side ? 'Свернуть меню' : 'Развернуть меню';
  // The names are gone then, so the pointer tells them.
  for (const button of [...all('[data-tab]'), $('account')]) button.title = layout.side ? '' : button.textContent.trim();
  for (const name of ['servers', 'traffic']) {
    const open = layout[`${name}Open`];
    const [low, high] = limit(name);
    const size = Math.max(low, Math.min(high, layout[name]));
    home.style.setProperty(`--${name}`, open ? `${size}px` : name === 'servers' ? '52px' : '50px');
    home.classList.toggle(`no-${name}`, !open);
    const splitter = $(`split-${name}`);
    splitter.setAttribute('aria-valuenow', size);
    splitter.setAttribute('aria-valuemin', low);
    splitter.setAttribute('aria-valuemax', high);
    const fold = $(`fold-${name}`);
    fold.setAttribute('aria-expanded', String(open));
    fold.title = fold.ariaLabel = open ? 'Свернуть панель' : 'Развернуть панель';
  }
}

function set(changes) {
  layout = { ...layout, ...changes };
  localStorage.setItem(KEY, JSON.stringify(layout));
  draw();
}

export const resetLayout = () => set(START);

$('side').addEventListener('click', () => set({ side: !layout.side }));
for (const name of ['servers', 'traffic']) {
  $(`fold-${name}`).addEventListener('click', () => set({ [`${name}Open`]: !layout[`${name}Open`] }));
  const splitter = $(`split-${name}`);
  const clamp = (size) => { const [low, high] = limit(name); return Math.round(Math.max(low, Math.min(high, size))); };
  splitter.addEventListener('pointerdown', (event) => {
    if (event.button || !layout[`${name}Open`]) return;
    splitter.setPointerCapture(event.pointerId);
    const axis = name === 'servers' ? 'clientX' : 'clientY';
    const [from, size] = [event[axis], clamp(layout[name])];
    document.body.classList.add('dragging');
    splitter.onpointermove = (move) => set({ [name]: clamp(size + from - move[axis]) });
    splitter.onlostpointercapture = () => {
      splitter.onpointermove = null;
      document.body.classList.remove('dragging');
    };
  });
  splitter.addEventListener('dblclick', () => set({ [name]: START[name] }));
  splitter.addEventListener('keydown', (event) => {
    const step = { ArrowLeft: 16, ArrowUp: 16, ArrowRight: -16, ArrowDown: -16 }[event.key];
    if (!step || !layout[`${name}Open`]) return;
    event.preventDefault();
    set({ [name]: clamp(layout[name] + step) });
  });
}
addEventListener('resize', draw);
onPage((page) => { if (page === 'home') draw(); });
draw();
