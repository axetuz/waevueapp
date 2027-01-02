// What all pages share: the state from the Rust side, the elements of the page and the texts for numbers.
// Texts from the network get into the page through textContent alone, never as HTML.

export const { invoke } = window.__TAURI__.core;
export const $ = (id) => document.getElementById(id);
export const all = (selector, from = document) => [...from.querySelectorAll(selector)];

const SVG = 'http://www.w3.org/2000/svg';

/** An element with properties and children. A property that is no property of the element is an attribute. */
export function el(tag, properties = {}, ...children) {
  const element = document.createElement(tag);
  for (const [name, value] of Object.entries(properties)) {
    if (name in element && !name.includes('-')) element[name] = value;
    else if (value != null && value !== false) element.setAttribute(name, value);
  }
  element.append(...children.filter((child) => child != null && child !== false));
  return element;
}

export function svg(tag, attributes = {}, ...children) {
  const element = document.createElementNS(SVG, tag);
  for (const [name, value] of Object.entries(attributes)) element.setAttribute(name, value);
  element.append(...children);
  return element;
}

export const icon = (name) => svg('svg', { 'aria-hidden': 'true' }, svg('use', { href: `#i-${name}` }));

/** A button with only a picture, and a name for those who do not see it. */
export function iconButton(name, title, onclick) {
  return el('button', { type: 'button', className: 'icon', title, ariaLabel: title, onclick }, icon(name));
}

// --- Texts

export function bytes(count) {
  const units = ['Б', 'КБ', 'МБ', 'ГБ', 'ТБ'];
  let i = 0;
  while (count >= 1000 && i < units.length - 1) { count /= 1024; i++; }
  const digits = i < 1 || count >= 100 ? 0 : i > 1 && count < 10 ? 2 : 1;
  return `${count.toFixed(digits).replace('.', ',')} ${units[i]}`;
}
export const speed = (count) => `${bytes(count)}/с`;

export function duration(seconds) {
  const part = (n) => String(Math.floor(n)).padStart(2, '0');
  const hours = Math.floor(seconds / 3600);
  return (hours ? `${hours}:` : '') + `${part(seconds / 60 % 60)}:${part(seconds % 60)}`;
}

export function plural(n, one, few, many) {
  const tail = n % 100 > 10 && n % 100 < 15 ? 0 : n % 10;
  return tail === 1 ? one : tail > 1 && tail < 5 ? few : many;
}

export const count = (n) => n.toLocaleString('ru-RU');

export const flag = (code) => /^[A-Z]{2}$/.test(code)
  ? String.fromCodePoint(...[...code].map((c) => 0x1F1E6 + c.charCodeAt(0) - 65)) : '🌐';

/** "Финляндия, Хельсинки" in two parts. */
export function parts(name) {
  const [country, ...city] = name.split(', ');
  return [country, city.join(', ')];
}

/** The network interface that the core makes, see android/backend/desktop.go. macOS gives it a number of its own. */
export const INTERFACES = { windows: 'Waevue', linux: 'waevue0', macos: 'utun' };

// --- The state

let view = null;
let page = 'home';
const watchers = [], guests = [];

export const current = () => view;
export const currentPage = () => page;
/** Calls back with every new state. */
export const onView = (callback) => watchers.push(callback);
/** Calls back when a page opens. */
export const onPage = (callback) => guests.push(callback);

/** Pages that belong to a button of the sidebar with another name. */
const HOMES = { chain: 'home', location: 'home', account: 'account', login: 'account', signup: 'account', reset: 'account' };

export function show(name) {
  const changed = page !== name;
  page = name;
  for (const section of all('[data-page]')) section.hidden = section.dataset.page !== name;
  const home = HOMES[name] ?? name;
  for (const button of [...all('[data-tab]'), $('account')]) {
    if ((button.dataset.tab ?? 'account') === home) button.setAttribute('aria-current', 'page');
    else button.removeAttribute('aria-current');
  }
  const tab = document.querySelector(`[data-tab="${home}"]`);
  const glider = $('glider');
  glider.style.opacity = tab ? 1 : 0;
  if (tab) glider.style.transform = `translateY(${tab.offsetTop}px)`;
  if (changed) closeFloating();
  for (const guest of guests) guest(name, changed);
}

/** Menus and hints belong to what was on the screen when they came. */
function closeFloating() {
  $('menu').hidden = true;
  $('tip').hidden = true;
}

let updating = null;
/** Asks for the state and draws it. Whoever asks meanwhile waits for the same answer. */
export function update() {
  updating ??= (async () => {
    try {
      view = await invoke('state', { zone: -new Date().getTimezoneOffset() });
      for (const watcher of watchers) watcher(view);
    } catch (error) {
      $('error').textContent = String(error);
    } finally {
      updating = null;
    }
  })();
  return updating;
}

/** Asks for something whose errors the next state shows. */
export async function act(command, fields) {
  const done = invoke(command, fields).catch(() => {});
  // The state changes at once («Выбираем сервер…») and again at the end.
  setTimeout(update, 50);
  await done;
  await update();
}

/** Changes settings; the error, if any, is thrown. */
export async function change(changes) {
  try {
    await invoke('change', { changes });
  } finally {
    await update();
  }
}

setInterval(() => { if (!document.hidden) update(); }, 1000);
document.addEventListener('visibilitychange', () => { if (!document.hidden) update(); });

// --- Forms

export const field = (form, name) => form.elements.namedItem(name);
export const onSubmit = (form, handler) => form.addEventListener('submit', (event) => { event.preventDefault(); handler(form); });

/** Runs a form: one request at a time, the error under the fields. Returns whether it worked out. */
export async function submit(form, work) {
  const status = form.querySelector('.status');
  const button = form.querySelector('.submit');
  if (button.disabled) return false;
  button.disabled = true;
  status.textContent = '';
  try {
    await work();
    return true;
  } catch (error) {
    status.textContent = String(error);
    return false;
  } finally {
    button.disabled = false;
  }
}

/** Buttons in a row of which one is chosen, also with the arrows. */
export function segments(box, key, choose) {
  const buttons = all('button', box);
  const pick = (button) => { set(button.dataset[key]); choose(button.dataset[key]); };
  const set = (value) => {
    for (const button of buttons) {
      const on = button.dataset[key] === value;
      button.setAttribute(button.getAttribute('role') === 'tab' ? 'aria-selected' : 'aria-checked', String(on));
      button.tabIndex = on ? 0 : -1;
    }
  };
  for (const [i, button] of buttons.entries()) {
    button.addEventListener('click', () => pick(button));
    button.addEventListener('keydown', (event) => {
      const step = { ArrowRight: 1, ArrowDown: 1, ArrowLeft: -1, ArrowUp: -1 }[event.key];
      if (!step) return;
      event.preventDefault();
      const next = buttons[(i + step + buttons.length) % buttons.length];
      next.focus();
      pick(next);
    });
  }
  return set;
}

// --- Above the page

/** Asks in a window of its own. `body` is what stands between the text and the buttons; `work` runs after
 *  the consent and may throw a text. Resolves to whether it was done. */
export function ask({ title, text = '', yes, body = [], work }) {
  const dialog = $('dialog');
  $('dialog-title').textContent = title;
  $('dialog-text').textContent = text;
  $('dialog-text').hidden = !text;
  $('dialog-yes').textContent = yes;
  $('dialog-status').textContent = '';
  $('dialog-body').replaceChildren(...body);
  dialog.returnValue = 'no';
  dialog.showModal();
  const form = dialog.querySelector('form');
  return new Promise((resolve) => {
    form.onsubmit = async (event) => {
      if (event.submitter?.value === 'no') return;
      event.preventDefault();
      if ($('dialog-yes').disabled) return;
      $('dialog-yes').disabled = true;
      try {
        await work();
        dialog.close('yes');
      } catch (error) {
        $('dialog-status').textContent = String(error);
      } finally {
        $('dialog-yes').disabled = false;
      }
    };
    dialog.onclose = () => resolve(dialog.returnValue === 'yes');
  });
}

/** Opens the menu at a point of the window. Its items are elements; those with role menuitem* get the arrows. */
export function openMenu(x, y, items) {
  const menu = $('menu');
  const before = document.activeElement;
  menu.replaceChildren(...items);
  menu.hidden = false;
  menu.style.left = menu.style.top = '0';
  const { offsetWidth: width, offsetHeight: height } = menu;
  menu.style.left = `${Math.max(8, Math.min(x, innerWidth - width - 8))}px`;
  menu.style.top = `${Math.max(8, Math.min(y, innerHeight - height - 8))}px`;
  const list = all('[role^="menuitem"]', menu);
  list[0]?.focus();
  menu.onkeydown = (event) => {
    const i = list.indexOf(document.activeElement);
    const next = { ArrowDown: i + 1, ArrowUp: i - 1 + list.length, Home: 0, End: list.length - 1 }[event.key];
    if (next != null) { event.preventDefault(); list[next % list.length].focus(); }
    if (event.key === 'Escape' || event.key === 'Tab') { event.preventDefault(); menu.hidden = true; before?.focus(); }
  };
}

export const menuItem = (name, text, onclick, { note = '', checked = null } = {}) => el('button', {
  type: 'button', role: checked == null ? 'menuitem' : 'menuitemradio', tabIndex: -1,
  'aria-checked': checked == null ? null : String(checked),
  onclick: () => { $('menu').hidden = true; onclick(); },
}, checked ? icon('check') : name ? icon(name) : el('i'), el('span', { textContent: text }), note && el('small', { textContent: note }));

document.addEventListener('pointerdown', (event) => { if (!$('menu').contains(event.target)) $('menu').hidden = true; }, true);
addEventListener('blur', () => { $('menu').hidden = true; });
addEventListener('resize', closeFloating);
// The menu of the browser has nothing to offer here but in the fields.
document.addEventListener('contextmenu', (event) => { if (!event.target.closest('input, textarea, #log, .notes')) event.preventDefault(); });

/** Shows a hint next to a point: elements in rows. */
export function tip(x, y, ...rows) {
  const box = $('tip');
  box.replaceChildren(...rows);
  box.hidden = false;
  const { offsetWidth: width, offsetHeight: height } = box;
  box.style.left = `${x + 14 + width > innerWidth - 8 ? x - 14 - width : x + 14}px`;
  box.style.top = `${Math.max(8, Math.min(y - height / 2, innerHeight - height - 8))}px`;
}
export const hideTip = () => { $('tip').hidden = true; };
