// The settings. Each one is saved as soon as it is changed.

import { $, INTERFACES, act, all, change, current, currentPage, el, field, invoke, onPage, onSubmit, onView, segments, show, update } from './state.js';
import { resetLayout } from './layout.js';

const status = $('settings-status');
const say = (error) => { status.textContent = error ? String(error) : ''; };
const save = (changes) => { say(''); return change(changes).catch(say); };

// --- Parts

let part = 'app';
const setPart = segments($('settings-tabs'), 'part', openPart);
function openPart(name) {
  part = name;
  for (const box of all('[data-part-page]')) box.hidden = box.dataset.partPage !== name;
  setPart(name);
  say('');
  $('update-mark').hidden = !current()?.update.version;
}
/** Opens the settings at one of their parts. */
export function showSettings(name) {
  openPart(name);
  show('settings');
}
openPart(part);

// --- What is only a value

for (const input of all('[data-set]')) {
  input.addEventListener('change', () => {
    const value = input.type === 'checkbox' ? input.checked : 'number' in input.dataset ? Number(input.value) : input.value;
    save({ [input.dataset.set]: value });
  });
}

$('autostart').addEventListener('change', async () => {
  say('');
  await invoke('set_autostart', { on: $('autostart').checked }).catch(say);
  await update();
});
$('reset-layout').addEventListener('click', resetLayout);
const still = matchMedia('(prefers-reduced-motion: reduce)');

const STRICT = {
  xray: 'Локальная сеть остаётся доступной. Может мешать виртуальным машинам, WSL и другим VPN.',
  mihomo: 'С ядром Mihomo блокируются только DNS-запросы, с Xray весь трафик.',
};
const CORES = [
  ['xray', 'Xray', 'То же ядро, что в мобильных приложениях. Поддерживает больше видов серверов.'],
  ['mihomo', 'Mihomo', 'Продолжение Clash Meta. Серверы, которые оно не поддерживает, отмечены в списке.'],
];
$('cores').append(...CORES.map(([value, title, note]) => el('label', { className: 'choice' },
  el('input', { type: 'radio', name: 'core', value, onchange: () => save({ core: value }) }), el('span', {}, title, el('small', { textContent: note })))));

// --- DNS

const dns = $('dns');
let typing = false;
const isOwn = () => field(dns, 'dns').value === 'own';
function drawDns() {
  $('own-dns').hidden = !isOwn();
}
for (const input of all('[name="dns"]', dns)) {
  input.addEventListener('change', () => {
    drawDns();
    // An own server is saved with its address.
    typing = isOwn();
    if (typing) field(dns, 'dns1').focus();
    else save({ dns: input.value });
  });
}
for (const name of ['dns1', 'dns2']) field(dns, name).addEventListener('input', () => { typing = true; });
onSubmit(dns, async () => {
  say('');
  try {
    await change({ dns: 'own', servers: [field(dns, 'dns1').value, field(dns, 'dns2').value] });
    typing = false;
  } catch (error) {
    say(error);
  }
});

// --- Drawing

onView((view) => {
  const { settings, system, autostart, portable } = view;
  document.body.classList.toggle('still', !settings.animations);
  $('update-mark').hidden = !view.update.version;
  $('update-mark').classList.toggle('warn', view.update.required);
  if (currentPage() !== 'settings') return;
  for (const input of all('[data-set]')) {
    const value = settings[input.dataset.set];
    if (input.type === 'checkbox') input.checked = value;
    else if (document.activeElement !== input) input.value = String(value);
  }
  $('autostart').checked = Boolean(autostart);
  $('autostart').disabled = autostart == null;
  $('autostart-note').textContent = portable ? 'Недоступно в портативной версии' : '';
  document.querySelector('[data-set="hidden"]').disabled = !autostart;
  $('animations-note').textContent = still.matches ? 'Выключены в настройках системы' : '';
  document.querySelector('[data-set="waves"]').disabled = still.matches || !settings.animations;
  document.querySelector('[data-set="waves_speed"]').disabled = still.matches || !settings.animations || settings.waves === 'never';
  $('interface').textContent = INTERFACES[system];
  $('strict').hidden = system !== 'windows';
  $('strict-note').textContent = STRICT[settings.core];
  for (const input of all('[name="core"]')) input.checked = input.value === settings.core;
  if (!typing) {
    field(dns, 'dns').value = settings.dns;
    field(dns, 'dns1').value = settings.servers[0] ?? '';
    field(dns, 'dns2').value = settings.servers[1] ?? '';
    drawDns();
  }
  drawUpdate(view);
});
onPage((page, changed) => {
  if (page !== 'settings') return;
  if (changed) typing = false;
  say('');
  update();
});

// --- A new version

const HOW = {
  windows: 'Затем запустите установщик.',
  linux: 'Затем установите пакет поверх этой версии.',
  macos: 'Затем замените приложение в папке «Программы».',
};
function drawUpdate({ update, portable, system, version: installed }) {
  const { version, site } = update;
  $('installed').textContent = installed;
  $('kind').textContent = portable ? 'Портативная версия' : '';
  $('release').hidden = !version;
  $('release-title').textContent = `Доступна версия ${version}`;
  $('release-required').hidden = !update.required;
  $('release-notes').hidden = !update.notes;
  $('release-notes').textContent = update.notes;
  $('download').hidden = !site;
  $('release-hint').textContent = site
    ? `Откроется ${site} в браузере. ${portable ? 'Затем закройте Waevue и распакуйте архив поверх этой папки: данные сохранятся.' : HOW[system] ?? ''}`
    : 'Ссылка на обновление недоступна.';
  $('check').disabled = update.checking;
  $('check').textContent = update.checking ? 'Проверяем…' : 'Проверить обновления';
  const line = $('update-status');
  line.classList.toggle('good', !update.error);
  line.textContent = update.error ?? (update.checked && !version && !update.checking ? 'Установлена последняя версия' : '');
}
let announced = '';
onView(({ update }) => {
  // As on the phones, a mandatory version shows itself, once and not in the middle of something else.
  if (update.version && update.required && announced !== update.version && currentPage() === 'home') {
    announced = update.version;
    showSettings('updates');
  }
});
$('check').addEventListener('click', () => act('check_updates'));
$('download').addEventListener('click', () => {
  invoke('download_update').catch((error) => { $('release-hint').textContent = String(error); });
});
