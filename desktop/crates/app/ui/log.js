// The log of the core.

import { $, currentPage, invoke, onPage } from './state.js';

let last = 0;
async function read() {
  if (currentPage() !== 'log' || document.hidden) return;
  const log = $('log');
  try {
    const [number, ...lines] = (await invoke('logs', { after: last })).split('\n');
    // A new core counts from the beginning.
    if (Number(number) < last) { last = 0; log.textContent = ''; return read(); }
    last = Number(number);
    if (lines.length) {
      const atEnd = log.scrollHeight - log.scrollTop - log.clientHeight < 40;
      log.append(lines.join('\n') + '\n');
      if (log.textContent.length > 400_000) log.textContent = log.textContent.slice(-200_000);
      if (atEnd) log.scrollTop = log.scrollHeight;
    }
  } catch (error) {
    if (!log.textContent) log.textContent = String(error);
  }
}
setInterval(read, 1500);
onPage((page) => { if (page === 'log') read(); });
for (const input of [$('log-level'), $('log-access')]) {
  input.addEventListener('change', () => invoke('log_level', { level: Number($('log-level').value), access: $('log-access').checked }).catch(() => {}));
}
