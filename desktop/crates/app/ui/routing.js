// The routes: the ready modes of the phone apps, and the rules of the user with hints while typing.

import { $, all, change, current, currentPage, el, icon, iconButton, invoke, menuItem, onPage, onView, onSubmit, openMenu, segments, update } from './state.js';
import { complete, explain, loadIndex, problem } from './geo.js';

const PRESETS = [[4, 'Россия напрямую'], [2, 'Локальная сеть напрямую'], [8, 'Блокировать локальную сеть'], [1, 'Весь трафик через VPN']];
const GROUPS = [['block', 'Блокировать', 'ban'], ['vpn', 'Через VPN', 'shield'], ['direct', 'Напрямую без VPN', 'globe']];
const SHOWN = 8;

const input = $('rule-text');
const status = $('rule-status');
let group = 'vpn';
/** The rule that is being changed. */
let instead = null;
let hints = [], chosen = -1;

const say = (text, bad = false) => { status.textContent = text; status.classList.toggle('bad', bad); };
const linesOf = (name) => current().settings.rules[name].split('\n').filter(Boolean);
const save = (changes) => change(changes).catch((error) => say(String(error), true));

// --- The modes

const toggle = (title, change) => {
  const box = el('button', { type: 'button', className: 'toggle', role: 'switch', onclick: () => change(box.getAttribute('aria-checked') !== 'true') }, icon('check'), title);
  return box;
};
const modes = PRESETS.map(([bit, title]) => ({
  bit,
  box: toggle(title, (on) => {
    const { mask } = current().settings;
    const next = bit === 1 ? 1 : on ? mask & ~1 | bit : mask & ~bit;
    save({ mask: next || 1 });
  }),
}));
const ads = toggle('Блокировка рекламы', (on) => save({ ads: on }));
$('presets').append(...modes.slice(0, 3).map((mode) => mode.box), ads, modes[3].box);

/** What the names of the modes do not say. */
function describe({ mask }) {
  return [
    !(mask & 4) && 'Без «Россия напрямую» российские сайты заблокированы, свои правила на них не действуют.',
    mask & 8 && 'Сеть, к которой подключён компьютер, остаётся доступной.',
  ].filter(Boolean).join(' ');
}

// --- The rules

const setGroup = segments($('rule-group'), 'group', (name) => { group = name; });
setGroup(group);

function edit(rule, name) {
  instead = rule;
  input.value = rule ?? '';
  if (name) setGroup(group = name);
  $('rule-add').textContent = rule ? 'Сохранить' : 'Добавить';
  $('rule-cancel').hidden = !rule;
  meaning();
}

/** Begins a rule about an address, from another page. */
export function suggest(site) {
  edit(null);
  input.value = site;
  input.focus();
  meaning();
}

async function place(text, name, old = null) {
  await invoke('place_rules', { group: name, text, instead: old });
  await update();
}
const move = (rule, name) => place(rule, name).catch((error) => say(String(error), true));

function remove(rule, name) {
  if (instead === rule) edit(null);
  invoke('remove_rule', { group: name, rule }).catch((error) => say(String(error), true)).then(update);
}

function ruleRow(rule, name) {
  const row = el('div', { className: 'rule', draggable: true, title: rule },
    el('button', { type: 'button', onclick: () => { edit(rule, name); input.focus(); } }, el('b', { textContent: rule }), el('small', { textContent: explain(rule) })),
    iconButton('x', `Удалить правило ${rule}`, () => remove(rule, name)));
  row.addEventListener('dragstart', (event) => { event.dataTransfer.setData('text/plain', rule); event.dataTransfer.effectAllowed = 'move'; });
  row.addEventListener('contextmenu', (event) => {
    event.preventDefault();
    const frame = row.getBoundingClientRect();
    openMenu(event.clientX || frame.left + 20, event.clientY || frame.bottom, [
      menuItem('pencil', 'Изменить', () => { edit(rule, name); input.focus(); }),
      ...GROUPS.filter(([other]) => other !== name).map(([other, title]) => menuItem('right', title, () => move(rule, other))),
      menuItem('x', 'Удалить', () => remove(rule, name)),
    ]);
  });
  return row;
}

const lists = GROUPS.map(([name, title, picture]) => {
  const list = el('div', { className: 'rules' });
  const number = el('small');
  const box = el('div', { className: 'group' }, el('header', {}, icon(picture), el('h2', { textContent: title }), number), list);
  let depth = 0;
  const over = (by) => { depth += by; box.classList.toggle('over', depth > 0); };
  box.addEventListener('dragenter', (event) => { event.preventDefault(); over(1); });
  box.addEventListener('dragleave', () => over(-1));
  box.addEventListener('dragover', (event) => event.preventDefault());
  box.addEventListener('drop', (event) => {
    event.preventDefault();
    over(-depth);
    const text = event.dataTransfer.getData('text/plain');
    if (text && !linesOf(name).includes(text)) move(text, name);
  });
  return { name, list, number, box };
});
$('groups').append(...lists.map((list) => list.box));

let drawn = '';
function draw() {
  if (currentPage() !== 'routing') return;
  const { settings } = current();
  for (const { bit, box } of modes) box.setAttribute('aria-checked', String(Boolean(settings.mask & bit)));
  ads.setAttribute('aria-checked', String(settings.ads));
  $('presets-note').textContent = describe(settings);
  const next = JSON.stringify(settings.rules);
  if (next === drawn) return;
  drawn = next;
  for (const { name, list, number } of lists) {
    const rules = linesOf(name);
    number.textContent = rules.length || '';
    list.replaceChildren(...(rules.length ? rules.map((rule) => ruleRow(rule, name)) : [el('p', { className: 'hint', textContent: 'Нет правил' })]));
  }
}

// --- Typing

/** One rule, or none when several are typed. */
const single = () => {
  const text = input.value.trim();
  return /^regexp:/i.test(text) || !/[\s,]/.test(text) ? text.toLowerCase() : '';
};

function meaning() {
  const text = input.value.trim();
  const rule = single();
  if (!text) say('');
  else if (!rule) say(`Правил: ${new Set(text.split(/[\s,]+/).filter(Boolean)).size}`);
  else if (/^[a-z]+:$/.test(rule)) say('');
  else if (rule.includes('://')) say('Из ссылки будет взят сайт');
  else {
    // While there are hints the name is not finished yet.
    const wrong = problem(rule);
    say(!wrong ? explain(rule.replace(/^\*\./, '')) : complete(rule).length ? '' : wrong);
  }
}

function drawHints() {
  const box = $('hints');
  hints = document.activeElement === input ? complete(input.value) : [];
  chosen = -1;
  box.hidden = !hints.length;
  input.setAttribute('aria-expanded', String(hints.length > 0));
  input.removeAttribute('aria-activedescendant');
  $('rule-tab').hidden = !hints.length;
  const more = hints.length - SHOWN;
  hints = hints.slice(0, SHOWN);
  box.replaceChildren(...hints.map((hint, i) => el('div', {
    role: 'option', id: `hint-${i}`, 'aria-selected': 'false',
    onpointerdown: (event) => { event.preventDefault(); take(i); },
  }, el('span', { textContent: hint.flag }), el('b', { textContent: hint.text }), el('small', { textContent: hint.detail }), i === 0 && el('kbd', { textContent: 'Tab' }))),
  ...(more > 0 ? [el('p', { className: 'hint', textContent: `Ещё ${more}, продолжайте ввод` })] : []));
  if (hints.length) box.scrollIntoView({ block: 'nearest' });
}

function choose(i) {
  chosen = (i + hints.length) % hints.length;
  all('[role="option"]', $('hints')).forEach((option, n) => {
    option.setAttribute('aria-selected', String(n === chosen));
    if (n === chosen) option.scrollIntoView({ block: 'nearest' });
  });
  input.setAttribute('aria-activedescendant', `hint-${chosen}`);
}

function take(i) {
  input.value = hints[i].text;
  input.focus();
  input.setSelectionRange(input.value.length, input.value.length);
  meaning();
  drawHints();
}

input.addEventListener('input', () => { meaning(); drawHints(); });
input.addEventListener('focus', drawHints);
input.addEventListener('blur', drawHints);
input.addEventListener('keydown', (event) => {
  if (event.isComposing) return;
  if (event.key === 'Escape') {
    if (!$('hints').hidden) $('hints').hidden = true;
    else if (instead != null) edit(null);
    return;
  }
  if ($('hints').hidden || !hints.length) return;
  if (event.key === 'ArrowDown') { event.preventDefault(); choose(chosen + 1); }
  if (event.key === 'ArrowUp') { event.preventDefault(); choose(chosen < 0 ? hints.length - 1 : chosen - 1); }
  if (event.key === 'Tab' && !event.shiftKey) { event.preventDefault(); take(Math.max(chosen, 0)); }
  if (event.key === 'Enter' && chosen >= 0) { event.preventDefault(); take(chosen); }
});
$('rule-tab').addEventListener('pointerdown', (event) => { event.preventDefault(); if (hints.length) take(0); });
$('rule-cancel').addEventListener('click', () => edit(null));

onSubmit($('rule-form'), async () => {
  const button = $('rule-add');
  if (button.disabled) return;
  button.disabled = true;
  try {
    await place(input.value, group, instead);
    edit(null);
    say('Сохранено');
  } catch (error) {
    say(String(error), true);
  } finally {
    button.disabled = false;
    input.focus();
    drawHints();
  }
});

onView(draw);
onPage(async (page) => {
  if (page !== 'routing') return;
  drawn = '';
  if (current()) draw();
  await loadIndex();
  drawn = '';
  if (current()) draw();
});
