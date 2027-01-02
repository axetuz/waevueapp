// The connection, and what every page has around it. The window only draws what the Rust side tells it and
// passes on what the user wants.

import { $, act, all, current, flag, onView, parts, show, update } from './state.js';
import { plasma } from './plasma.js';
import './layout.js';
import './servers.js';
import './traffic.js';
import './apps.js';
import './routing.js';
import './settings.js';
import './account.js';
import './log.js';

const move = plasma($('plasma'));
const SPEEDS = { slow: .5, normal: 1, fast: 2 };

/** Two lines of a heading, the first one grey. One line alone is white. */
function heading(element, first, second) {
  const before = element.textContent;
  element.children[0].textContent = second ? first : '';
  element.children[1].textContent = second || first;
  element.classList.toggle('long', Math.max(first.length, second.length) > 12);
  if (before && before !== element.textContent) appear(element);
}

/** Runs the animation of an element that has got something new. */
function appear(element) {
  element.classList.remove('fresh');
  void element.offsetWidth;
  element.classList.add('fresh');
}

/** What the button is going to ask for: the service that makes the interface needs the rights of an administrator. */
function consent({ trouble, portable, system }) {
  if (trouble === 'outdated') return portable ? 'Служба установленного Waevue остановится, пока открыта эта версия.' : 'Служба Waevue обновится, понадобятся права администратора.';
  if (trouble !== 'absent') return '';
  return system === 'windows' ? 'Windows спросит разрешение на запуск службы.' : 'Система спросит пароль администратора для запуска службы.';
}

onView((view) => {
  const { status, settings, servers } = view;
  const on = status.phase === 'on';
  const busy = Boolean(view.step) || status.phase === 'starting' || status.phase === 'stopping';

  const chosen = settings.chained ? null : servers.find((server) => server.name === settings.server);
  const place = status.server?.name ?? chosen?.name;
  const hops = place?.split(' → ') ?? (settings.chained ? settings.chain : []);
  // Of a chain the exit is what the sites see.
  if (hops.length > 1) heading($('place'), 'Мультикаскад', parts(hops.at(-1))[0]);
  else if (place) heading($('place'), ...parts(place));
  else if (view.signed_in && servers.length) heading($('place'), 'Самый быстрый', 'сервер');
  else if (view.signed_in) heading($('place'), view.loading ? 'Загружаем' : 'Нет', view.loading ? 'серверы' : 'серверов');
  else heading($('place'), 'waevue', 'VPN');

  const state = $('state');
  const text = status.foreign ? 'Включён другим пользователем' : view.step ?? (status.phase === 'starting' ? 'Подключаемся…'
    : status.phase === 'stopping' ? 'Отключаемся…' : on ? 'Подключено' : status.phase === 'failed' ? 'Соединение потеряно' : 'Не подключено');
  // Only when it has changed: a screen reader says it, and it moves.
  if (state.lastChild.textContent !== text) {
    state.lastChild.textContent = text;
    appear(state.lastChild);
  }
  state.className = `state ${busy ? 'warn busy' : status.phase === 'failed' ? 'warn' : on ? 'good' : ''}`;
  const { exit } = view;
  $('exit').textContent = on && !busy && !status.foreign
    ? !exit ? 'Проверяем соединение…' : exit.ms > 0 ? [exit.ip && `${flag(exit.country)} ${exit.ip}`, `${exit.ms} мс`, exit.ipv6 && 'IPv6'].filter(Boolean).join('  ·  ')
      : exit.other ? `Сервер не отвечает. Соединение идёт через «${exit.other}»: если это другой VPN, отключите его.` : 'Сервер не отвечает. Выберите другой.'
    : view.signed_in && servers.length && !busy ? consent(view) : '';
  document.querySelector('.hero').classList.toggle('on', on);
  const waves = settings.waves === 'always' || settings.waves === 'connected' && (on || busy);
  move(settings.animations && waves ? SPEEDS[settings.waves_speed] : 0);

  const power = $('power');
  power.classList.toggle('secondary', on || busy);
  power.disabled = status.phase === 'stopping' || status.foreign || (!on && !busy && view.loading && !servers.length);
  power.textContent = busy ? 'Отменить' : on ? 'Отключиться' : !view.signed_in ? 'Войти' : servers.length || view.loading ? 'Подключиться' : 'Обновить список';
  $('error').textContent = status.error ?? view.error ?? (view.trouble === 'untrusted' ? 'Канал службы Waevue занят другой программой. Перезагрузите компьютер.' : '');
  $('stale').hidden = !view.stale || busy;
});

for (const button of all('[data-tab]')) button.addEventListener('click', () => show(button.dataset.tab));
for (const button of all('[data-open]')) button.addEventListener('click', () => show(button.dataset.open));

$('power').addEventListener('click', () => {
  const view = current();
  if (!view) return;
  const { phase } = view.status;
  if (view.step || phase === 'on' || phase === 'starting') act('disconnect');
  else if (!view.signed_in) show('login');
  else act(view.servers.length ? 'connect' : 'refresh');
});
$('reconnect').addEventListener('click', () => act('reconnect'));

show('home');
update();
