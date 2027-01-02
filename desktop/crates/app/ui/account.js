// Signing in, signing up, a new password, and the profile.

import { $, act, all, bytes, current, currentPage, el, field, hideTip, invoke, onPage, onSubmit, onView, show, submit, tip, update } from './state.js';

$('account').addEventListener('click', () => show(current()?.signed_in ? 'account' : 'login'));

onView((view) => {
  const { account, signed_in: signedIn, factor } = view;
  $('account-name').textContent = signedIn ? account?.name ?? 'Аккаунт' : 'Войти';
  $('account-note').textContent = signedIn ? account ? `${account.plan} · ${account.days}` : '' : 'или создать аккаунт';
  $('account-plan').textContent = account?.plan ?? '-';
  $('account-days').textContent = account?.days ?? '-';
  $('account-balance').textContent = account?.balance ?? '-';
  $('volatile').hidden = view.persistent;
  $('login-form').hidden = Boolean(factor);
  $('factor-form').hidden = !factor;
  if (factor) {
    $('factor-text').textContent = factor.totp && factor.backup ? 'Введите код из приложения-аутентификатора или резервный код.'
      : factor.totp ? 'Введите код из приложения-аутентификатора.' : 'Введите резервный код.';
  }
  if (signedIn && ['login', 'signup'].includes(currentPage())) show('home');
  if (!signedIn && currentPage() === 'account') show('login');
});
onPage((page, changed) => {
  if (changed && ['login', 'signup', 'reset'].includes(page)) document.querySelector(`[data-page="${page}"] form:not([hidden]) input`)?.focus();
});

// --- Signing in

onSubmit($('login-form'), async (form) => {
  const [login, password] = ['login', 'password'].map((name) => field(form, name).value);
  await submit(form, () => invoke('sign_in', { login, password }));
  field(form, 'password').value = '';
  await update();
});
onSubmit($('factor-form'), async (form) => {
  const code = field(form, 'code').value;
  await submit(form, () => invoke('verify_factor', { code }));
  field(form, 'code').value = '';
  await update();
  // The sign-in begins again: its form has to say why.
  if (!current().factor && !current().signed_in) $('login-form').querySelector('.status').textContent = form.querySelector('.status').textContent;
});
$('factor-cancel').addEventListener('click', () => act('cancel_factor'));
$('sign-out').addEventListener('click', async () => {
  const status = $('account-status');
  status.textContent = '';
  await invoke('sign_out').catch((error) => { status.textContent = String(error); });
  await update();
});

// Sign-up and password reset: an address, then the code from the mail.
for (const section of all('[data-page="signup"], [data-page="reset"]')) {
  const [mail, code] = [section.querySelector('.mail'), section.querySelector('.code')];
  const again = section.querySelector('.again');
  let timer;
  const wait = (seconds) => {
    clearInterval(timer);
    const tick = () => {
      again.disabled = seconds > 0;
      again.textContent = seconds > 0 ? `Новый код через ${seconds} с` : 'Отправить код ещё раз';
      if (seconds-- <= 0) clearInterval(timer);
    };
    tick();
    timer = setInterval(tick, 1000);
  };
  const request = (form) => submit(form, async () => {
    wait(await invoke(mail.dataset.command, { email: field(mail, 'email').value }));
    mail.hidden = true;
    code.hidden = false;
  });
  onSubmit(mail, request);
  again.addEventListener('click', () => request(code));
  onSubmit(code, async () => {
    const value = Object.fromEntries(new FormData(code));
    value.email = field(mail, 'email').value;
    const reset = code.dataset.command === 'confirm_reset';
    const done = await submit(code, () => invoke(code.dataset.command, reset ? value : { form: value }));
    if (!done) return;
    code.reset();
    code.hidden = true;
    mail.hidden = false;
    await update();
    show(reset ? 'login' : 'home');
  });
}

// --- The profile

let profile = null;
/** Whose profile that is. */
let owner = null;
/** A new picture in Base64, '' to remove the old one, null to leave it. */
let picture = null;
const form = $('profile-form');

function face(box, source, name) {
  const letter = (name ?? '').replace(/^@/, '').slice(0, 1).toUpperCase();
  box.replaceChildren(source ? el('img', { src: source, alt: '' }) : letter);
}

function drawProfile() {
  const { account, signed_in: signedIn } = current();
  const name = profile?.name || account?.name || 'Аккаунт';
  $('member-name').textContent = name;
  $('member-mail').textContent = !profile ? '' : [profile.username && `@${profile.username}`, profile.email, profile.verified ? 'почта подтверждена' : 'почта не подтверждена'].filter(Boolean).join(' · ');
  const shown = picture == null ? profile?.picture : picture && `data:image/jpeg;base64,${picture}`;
  face($('initial'), shown, name);
  $('avatar-remove').hidden = !shown;
  $('profile-edit').disabled = !profile;
  $('profile-edit').hidden = !form.hidden;
  if (signedIn) face($('face-small'), profile?.picture, name);
}

async function loadProfile() {
  $('profile-status').textContent = '';
  try {
    profile = await invoke('profile');
  } catch (error) {
    if (currentPage() === 'account') $('profile-status').textContent = String(error);
  }
  drawProfile();
}

const small = $('face-small').firstElementChild;
onView((view) => {
  const who = view.signed_in ? view.account?.name ?? '' : null;
  if (who === owner) return;
  // The first sign, another account or a new name.
  if (owner == null || who == null) profile = null;
  owner = who;
  if (who == null) $('face-small').replaceChildren(small);
  else if (who) loadProfile();
});

function edit(on) {
  form.hidden = !on;
  picture = null;
  form.querySelector('.status').textContent = '';
  if (on) {
    field(form, 'name').value = profile.name;
    field(form, 'username').value = profile.username;
    field(form, 'name').focus();
  }
  drawProfile();
}
$('profile-edit').addEventListener('click', () => edit(true));
$('profile-cancel').addEventListener('click', () => edit(false));
$('avatar-remove').addEventListener('click', () => { picture = ''; drawProfile(); });
const pick = () => { if (!profile) return; if (form.hidden) edit(true); $('avatar-file').click(); };
$('avatar').addEventListener('click', pick);
$('avatar-pick').addEventListener('click', pick);

const SOURCE = 16 * 1024 * 1024, PICTURE = 256 * 1024;
/** The middle of a picture as a square JPEG, as small as the server wants it. */
async function shrink(file) {
  if (file.size > SOURCE) throw 'Файл больше 16 МБ';
  const image = await createImageBitmap(file).catch(() => { throw 'Не удалось прочитать изображение'; });
  const side = Math.min(image.width, image.height);
  for (const size of [512, 384, 256]) {
    const canvas = el('canvas', { width: Math.min(size, side), height: Math.min(size, side) });
    const context = canvas.getContext('2d');
    context.fillStyle = '#fff';
    context.fillRect(0, 0, canvas.width, canvas.height);
    context.drawImage(image, (image.width - side) / 2, (image.height - side) / 2, side, side, 0, 0, canvas.width, canvas.height);
    for (const quality of [.9, .75, .6]) {
      const text = canvas.toDataURL('image/jpeg', quality).split(',')[1];
      if (text.length * 3 / 4 <= PICTURE) return text;
    }
  }
  throw 'Не удалось уменьшить изображение';
}
$('avatar-file').addEventListener('change', async () => {
  const [file] = $('avatar-file').files;
  $('avatar-file').value = '';
  if (!file) return;
  const status = form.querySelector('.status');
  status.textContent = '';
  try {
    picture = await shrink(file);
  } catch (error) {
    status.textContent = String(error);
  }
  drawProfile();
});
onSubmit(form, async () => {
  const value = { name: field(form, 'name').value, username: field(form, 'username').value, picture };
  if (!await submit(form, () => invoke('save_profile', { form: value }))) return;
  edit(false);
  await loadProfile();
  if (!$('profile-status').textContent) {
    $('profile-status').className = 'status good';
    $('profile-status').textContent = 'Профиль сохранён';
    setTimeout(() => { $('profile-status').className = 'status'; $('profile-status').textContent = ''; }, 3000);
  }
});

// --- The traffic by days

const DAY = 24 * 3600 * 1000;
let days = [], marked = -1;
const dateOf = (i) => new Date(Date.now() - (days.length - 1 - i) * DAY).toLocaleDateString('ru-RU', { day: 'numeric', month: 'long', year: 'numeric' });

async function loadDays() {
  if (currentPage() !== 'account') return;
  days = await invoke('history').catch(() => []);
  const most = Math.max(...days, 1);
  const level = (value) => value ? 1 + Math.floor(4 * Math.sqrt(value / most)) : 0;
  $('days-map').replaceChildren(...days.map((value, i) => {
    const cell = el('i', { className: `level${level(value)}` });
    cell.classList.toggle('marked', i === marked);
    cell.addEventListener('pointerenter', () => { mark(i); });
    return cell;
  }));
  const sum = days.reduce((a, b) => a + b, 0);
  $('days-total').textContent = `${bytes(sum)} за 18 недель`;
  const list = days.map((value, i) => [value, i]).filter(([value]) => value).reverse();
  $('days-list').replaceChildren(...(list.length ? list.map(([value, i]) => el('p', {}, el('span', { textContent: dateOf(i) }), el('b', { textContent: bytes(value) })))
    : [el('p', { className: 'hint', textContent: 'История появится после первого подключения.' })]));
}
function mark(i) {
  const cells = $('days-map').children;
  cells[marked]?.classList.remove('marked');
  marked = i;
  if (!cells[i]) return hideTip();
  cells[i].classList.add('marked');
  const frame = cells[i].getBoundingClientRect();
  tip(frame.right, frame.top + frame.height / 2, el('b', { textContent: bytes(days[i]) }), el('small', { textContent: dateOf(i) }));
}
const map = $('days-map');
map.addEventListener('pointerleave', () => mark(-1));
map.addEventListener('blur', () => mark(-1));
map.addEventListener('keydown', (event) => {
  const step = { ArrowLeft: -7, ArrowRight: 7, ArrowUp: -1, ArrowDown: 1 }[event.key];
  if (!step || !days.length) return;
  event.preventDefault();
  mark(Math.max(0, Math.min(days.length - 1, (marked < 0 ? days.length - 1 : marked + step))));
});
onPage((page, changed) => {
  if (page !== 'account') return;
  if (changed) edit(false);
  loadDays();
  if (!profile && current()?.signed_in) loadProfile();
});
