// The grey waves behind the connection, from the first screen of the site (HeroBackground.vue). Drawn small
// and stretched, 24 times a second, and only while they are on the screen.

const WIDTH = 112;
const still = matchMedia('(prefers-reduced-motion: reduce)');

const shades = Uint8Array.from({ length: 256 }, (_, i) => {
  const t = i / 255;
  return t < .35 ? 8 + t / .35 * 50 : t < .75 ? 58 + (t - .35) / .4 * 130 : 188 + (t - .75) / .25 * 62;
});

/** Returns what sets the speed of the waves: 1 is the usual one, 0 stops them. */
export function plasma(canvas) {
  const context = canvas.getContext('2d', { alpha: false });
  let image, speed = 0, time = 0, last = 0, frame = 0;

  function paint() {
    const height = Math.max(2, Math.round(WIDTH * canvas.clientHeight / (canvas.clientWidth || 1)));
    if (!image || canvas.height !== height) {
      canvas.width = WIDTH;
      canvas.height = height;
      image = context.createImageData(WIDTH, height);
    }
    const scale = 1 / Math.min(WIDTH, height);
    const pixels = new Uint32Array(image.data.buffer);
    for (let y = 0, i = 0; y < height; y++) {
      const dy = (y - height / 2) * scale;
      for (let x = 0; x < WIDTH; x++, i++) {
        const dx = (x - WIDTH / 2) * scale;
        const sum = Math.sin(dx * 8 + time * 1.3) + Math.sin(dy * 6 - time * 1.1) + Math.sin((dx + dy) * 5 + time * .7) * .6
          + Math.sin(Math.hypot(dx, dy) * 14 - time * 1.6) * .9 + Math.sin(dx * 3 - dy * 4 + time * .9) * .5;
        const shade = shades[Math.min(255, Math.max(0, ((sum / 4 + 1) / 2 - .35) * 1.7 * 255)) | 0];
        pixels[i] = 0xff000000 | shade << 16 | shade << 8 | shade;
      }
    }
    context.putImageData(image, 0, 0);
  }

  // On another page the canvas has no size.
  const moves = () => speed > 0 && !document.hidden && !still.matches && canvas.clientWidth > 0;
  function step(now) {
    frame = moves() ? requestAnimationFrame(step) : 0;
    if (!frame || now - last < 40) return;
    time += Math.min(now - last, 100) * .0006 * speed;
    last = now;
    paint();
  }
  const wake = () => { if (!frame && moves()) frame = requestAnimationFrame(step); };

  new ResizeObserver(() => { if (canvas.clientWidth) paint(); wake(); }).observe(canvas);
  document.addEventListener('visibilitychange', wake);
  still.addEventListener('change', wake);
  return (value) => { speed = value; wake(); };
}
