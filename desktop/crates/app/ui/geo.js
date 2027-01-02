// What a rule may be and what it means: the hints of the phone apps (Completion.java, GeoIndex.java).

import { count, flag, invoke, plural } from './state.js';

/** The best known lists, the most useful first: an empty search shows them in this order. */
const SITES = new Map(Object.entries({
  'category-ads-all': 'Реклама и трекеры', 'category-ru': 'Сайты России', 'category-gov-ru': 'Госсайты России',
  'category-bank-ru': 'Банки России', 'category-media-ru': 'СМИ России', google: 'Google', youtube: 'YouTube',
  telegram: 'Телеграм', whatsapp: 'WhatsApp, Ватсап', instagram: 'Инстаграм', facebook: 'Фейсбук',
  twitter: 'Твиттер', x: 'X, Твиттер', tiktok: 'ТикТок', discord: 'Дискорд', openai: 'OpenAI, ChatGPT',
  anthropic: 'Anthropic, Claude', 'category-ai-!cn': 'Нейросети', netflix: 'Нетфликс', spotify: 'Спотифай',
  twitch: 'Твич', steam: 'Стим', 'category-games': 'Игры', 'category-social-media-!cn': 'Социальные сети',
  'category-communication': 'Мессенджеры и звонки', 'category-entertainment': 'Развлечения, видео и музыка',
  'category-porn': 'Сайты для взрослых', 'category-finance': 'Финансы', 'category-cryptocurrency': 'Криптовалюты',
  'category-dev': 'Для разработчиков', 'category-ecommerce': 'Магазины', 'category-public-tracker': 'Торрент-трекеры',
  'category-speedtest': 'Проверка скорости', 'category-vpnservices': 'VPN-сервисы', 'category-ip-geo-detect': 'Определение страны по IP',
  github: 'GitHub', microsoft: 'Microsoft, Windows', apple: 'Apple, iCloud', amazon: 'Amazon', cloudflare: 'Cloudflare',
  yandex: 'Яндекс', vk: 'ВКонтакте', mailru: 'Mail.ru', ozon: 'Озон', wildberries: 'Вайлдберриз', avito: 'Авито',
  sberbank: 'Сбербанк', kinopoisk: 'Кинопоиск', 'tld-ru': 'Домены .ru, .рф, .su', private: 'Локальные имена',
  cn: 'Китай', 'geolocation-cn': 'Сайты Китая', 'geolocation-!cn': 'Всё, кроме Китая',
}));
const COUNTRIES = ['private', 'ru', 'ua', 'by', 'kz', 'us', 'de', 'nl', 'fi', 'gb', 'fr', 'tr', 'cn'];
const ATTRIBUTES = { ads: 'только реклама', telemetry: 'только сбор данных', cn: 'только доступное из Китая', '!cn': 'только недоступное из Китая' };
const PREFIXES = [
  ['geosite:', 'Готовый список сайтов: реклама, соцсети, сервисы'], ['geoip:', 'Все адреса страны'], ['domain:', 'Домен и его поддомены'],
  ['full:', 'Только этот домен'], ['keyword:', 'Слово в имени сайта'], ['regexp:', 'Регулярное выражение'],
];

const names = new Intl.DisplayNames('ru', { type: 'region' });
function titleOf(ip, code) {
  if (!ip) return SITES.get(code) ?? '';
  if (code === 'private') return 'Локальная сеть';
  try { return /^[a-z]{2}$/.test(code) ? names.of(code.toUpperCase()) : code; } catch { return code; }
}

let index = null;
/** Reads the lists once. Without the service there are none, and the rules can still be typed. */
export async function loadIndex() {
  if (index) return;
  const text = await invoke('geo').catch(() => null);
  if (typeof text === 'string') index = parse(text);
}

export function parse(text) {
  const [sites, countries, all] = [[], [], new Map()];
  for (const line of text.split('\n')) {
    const [kind, code, size, attributes] = line.split('\t');
    if (!size) continue;
    const ip = kind === 'ip', title = titleOf(ip, code);
    const category = { ip, code, title, search: title.toLowerCase(), size: Number(size), attributes: attributes ? attributes.split(',') : [], rule: `${ip ? 'geoip:' : 'geosite:'}${code}` };
    (ip ? countries : sites).push(category);
    all.set(category.rule, category);
  }
  // The known ones in their order, then the rest by name.
  const known = (list, order) => {
    const places = new Map([...order].map((code, i) => [code, i]));
    const place = (category) => places.get(category.code) ?? places.size;
    list.sort((a, b) => place(a) - place(b) || (a.title || a.code).localeCompare(b.title || b.code, 'ru'));
  };
  known(sites, SITES.keys());
  known(countries, COUNTRIES);
  return { sites, countries, all };
}

const sizeOf = ({ ip, size }) => `${count(size)} ${ip ? plural(size, 'сеть', 'сети', 'сетей') : plural(size, 'запись', 'записи', 'записей')}`;
const attributeOf = (key) => ATTRIBUTES[key] ?? `@${key}`;

/** 0 is the best match, -1 is none. */
function rank({ ip, code, search }, text) {
  if (code === text) return 0;
  // A country is asked for by its name, a list by its code.
  const [named, coded] = [search.startsWith(text), code.startsWith(text)];
  if (named || coded) return (ip ? named : coded) ? 1 : 2;
  if (search.includes(` ${text}`) || code.includes(`-${text}`)) return 3;
  return code.includes(text) || search.includes(text) ? 4 : -1;
}

function hint(category, sign = '') {
  const size = sizeOf(category);
  const title = sign ? `Все, кроме: ${category.title}` : category.title;
  return {
    text: category.ip ? `geoip:${sign}${category.code}` : category.rule,
    detail: title ? `${title} · ${size}` : size,
    flag: category.ip && category.code.length === 2 ? flag(category.code.toUpperCase()) : '',
  };
}

function categories(list, text, sign) {
  // Inside a rank the list keeps its own order: the known categories first.
  const ranks = [[], [], [], [], []];
  for (const category of list) {
    const place = text ? rank(category, text) : 1;
    if (place >= 0) ranks[place].push(category);
  }
  return ranks.flat().flatMap((category) => [
    hint(category, sign),
    ...(category.code === text ? category.attributes.map((key) => ({ text: `${category.rule}@${key}`, detail: attributeOf(key), flag: '' })) : []),
  ]);
}

/** Without a prefix: «россия», «telegram» or a site such as youtube.com find their lists. */
function everywhere(text, { sites, countries, all }) {
  const labels = text.split('.');
  if (labels.length > 1) {
    const site = all.get(`geosite:${labels.at(-2)}`);
    return site ? [hint(site)] : [];
  }
  const places = categories(countries, text, '');
  const lists = categories(sites, text, '');
  // Two letters are a country, longer words are more often a service.
  return text.length === 2 ? [...places, ...lists] : [...lists.slice(0, 3), ...places.slice(0, 3), ...lists.slice(3)];
}

function attributes(value, { all }) {
  const last = value.lastIndexOf('@');
  const [before, typed] = [value.slice(0, last), value.slice(last + 1)];
  const [code, ...used] = before.split('@');
  return (all.get(`geosite:${code}`)?.attributes ?? []).filter((key) => key.startsWith(typed) && !used.includes(key))
    .map((key) => ({ text: `geosite:${before}@${key}`, detail: attributeOf(key), flag: '' }));
}

/** What the text may become: { text, detail, flag, open }, where an open one is not finished yet. */
export function complete(typed, lists = index) {
  const text = typed.trim().toLowerCase();
  if (/^[0-9.:/]+$/.test(text) || text.includes('://') || /[\s,]/.test(text)) return [];
  const colon = text.indexOf(':');
  const [kind, value] = [text.slice(0, Math.max(colon, 0)), text.slice(colon + 1)];
  let found = [];
  if (colon < 0) {
    found = PREFIXES.filter(([prefix]) => prefix.startsWith(text)).map(([prefix, detail]) => ({ text: prefix, detail, flag: '', open: true }));
    if (lists && text.length > 1) found.push(...everywhere(text, lists));
  } else if (lists && kind === 'geosite') {
    found = value.includes('@') ? attributes(value, lists) : categories(lists.sites, value, '');
  } else if (lists && kind === 'geoip') {
    const except = value.startsWith('!');
    found = categories(lists.countries, except ? value.slice(1) : value, except ? '!' : '');
  }
  // The only hint that is already there says nothing new.
  return found.length === 1 && found[0].text === text ? [] : found;
}

/** Why the core would refuse the list that a rule names, or ''. */
export function problem(rule, lists = index) {
  const [, kind, value] = /^(geosite|geoip):(.*)$/.exec(rule) ?? [];
  if (!kind || !lists) return '';
  const [code, ...keys] = value.replace(/^!/, kind === 'geoip' ? '' : '!').split('@');
  const found = lists.all.get(`${kind}:${code}`);
  if (!found) return `В ${kind === 'geoip' ? 'GeoIP нет страны' : 'GeoSite нет списка'} «${code}»`;
  const wrong = keys.find((key) => !found.attributes.includes(key));
  return wrong == null ? '' : `У списка «${code}» нет отметки @${wrong}`;
}

/** What a rule means, in words. */
export function explain(rule, lists = index) {
  const [, kind, value] = /^(?:(geosite|geoip|domain|full|keyword|regexp):)?(.*)$/s.exec(rule);
  if (kind === 'geoip') {
    const except = value.startsWith('!');
    return `${except ? 'Все адреса, кроме: ' : 'Адреса: '}${titleOf(true, except ? value.slice(1) : value)}`;
  }
  if (kind === 'geosite') {
    const [code, ...keys] = value.split('@');
    const found = lists?.all.get(`geosite:${code}`);
    return [titleOf(false, code) || 'Список сайтов', ...(keys.length ? keys.map(attributeOf) : found ? [sizeOf(found)] : [])].join(' · ');
  }
  if (kind === 'full') return 'Только этот домен, без поддоменов';
  if (kind === 'keyword') return `Все домены, в имени которых есть «${value}»`;
  if (kind === 'regexp') return 'Домены по регулярному выражению';
  if (/^[0-9.]+(\/\d+)?$/.test(rule) || /^[0-9a-f:.]*:[0-9a-f:.]*(\/\d+)?$/i.test(rule)) return rule.includes('/') ? 'Сеть' : 'Один адрес';
  return 'Домен и все поддомены';
}
