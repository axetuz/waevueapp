// Lines over time in SVG: a quiet grid, one axis, and a pointer that finds the moment.

import { count, el, hideTip, svg, tip } from './state.js';

/** Room for the words of the axes. */
const EDGE = { top: 7, right: 2, bottom: 20, left: 58 };

/** The end of the axis: a round number. Of bytes each unit begins anew after 1024. */
function ceiling(value, base) {
  let unit = 1;
  while (value > unit * 500 && base > 10) unit *= base;
  // Of things that are counted the half has to be a whole number too.
  for (let step = unit; ; step *= 10) for (const n of base > 10 ? [1, 2, 5] : [2, 4, 10]) if (n * step >= value) return n * step;
}

/**
 * series: [{ name, color, at }], where `at` takes a second of the tunnel and returns a number.
 * format: the text of a number. sum: whether the seconds of one point are added up, not averaged.
 * floor: the smallest end of the axis. bare: only the lines, without words and the pointer.
 */
export function chart(box, { series, format, base = 1024, sum = false, floor = 1, bare = false }) {
  let points = [], size = 1, span = 60, ending = 0, hover = null;
  const root = svg('svg');
  box.append(root);

  /** seconds: the newest last; number: the one of the last second; end: when that was. */
  function set(seconds, number, period, end) {
    [span, ending] = [period, end];
    const width = Math.max(100, (box.clientWidth || 300) - (bare ? 0 : EDGE.left));
    // No more points than there is room for. Their borders stay in place while time goes on.
    size = Math.max(1, Math.ceil(span / (width / 2.5)));
    points = [];
    const shown = seconds.slice(-span);
    const first = number - shown.length + 1;
    for (const [i, second] of shown.entries()) {
      const at = Math.floor((first + i) / size);
      let point = points.at(-1);
      if (point?.at !== at) points.push(point = { at, size: 0, values: series.map(() => 0), age: 0 });
      point.size++;
      point.age = shown.length - 1 - i;
      series.forEach((line, n) => { point.values[n] += line.at(second); });
    }
    if (!sum) for (const point of points) point.values = point.values.map((value) => value / point.size);
    draw();
  }

  const place = () => {
    const [width, height] = [box.clientWidth, box.clientHeight];
    const edge = bare ? { top: 3, right: 0, bottom: 2, left: 0 } : EDGE;
    const top = ceiling(Math.max(floor, ...points.flatMap((point) => point.values)), base);
    return {
      width, height, top,
      x: (point) => edge.left + (width - edge.left - edge.right) * (1 - (point.age + (size - 1) / 2) / Math.max(1, span - 1)),
      y: (value) => edge.top + (height - edge.top - edge.bottom) * (1 - value / top),
    };
  };

  function draw() {
    const { width, height, top, x, y } = place();
    if (width < 20 || height < 20) return;
    root.setAttribute('viewBox', `0 0 ${width} ${height}`);
    const parts = [];
    if (!bare) {
      for (const value of [0, top / 2, top]) {
        parts.push(svg('line', { x1: EDGE.left, x2: width, y1: y(value), y2: y(value), class: value ? 'grid' : 'grid base' }));
        if (value) parts.push(text(EDGE.left - 8, y(value) + 4, axis(value), 'end'));
      }
      const minutes = span / 60;
      parts.push(text(EDGE.left, height - 4, width < 260 ? `${minutes} мин` : `${minutes} мин назад`), text(width, height - 4, 'сейчас', 'end'));
    }
    series.forEach((line, n) => {
      if (!points.length) return;
      const path = points.map((point, i) => `${i ? 'L' : 'M'}${x(point).toFixed(1)} ${y(point.values[n]).toFixed(1)}`).join('');
      if (!n) parts.push(svg('path', { d: `${path}L${x(points.at(-1)).toFixed(1)} ${y(0)}L${x(points[0]).toFixed(1)} ${y(0)}Z`, class: `area ${line.color}` }));
      parts.push(svg('path', { d: path, class: `line ${line.color}` }));
    });
    if (hover != null && points.length) {
      const point = nearest(hover);
      const at = x(point);
      parts.push(svg('line', { x1: at, x2: at, y1: EDGE.top, y2: y(0), class: 'cross' }));
      series.forEach((line, n) => parts.push(svg('circle', { cx: at, cy: y(point.values[n]), r: 4, class: `dot ${line.color}` })));
      describe(point, at);
    }
    root.replaceChildren(...parts);
  }

  const axis = (value) => base > 10 ? format(value).replace(/,0+(?=\D)/, '') : count(value);
  const text = (x, y, content, anchor = 'start') => {
    const label = svg('text', { x, y, 'text-anchor': anchor });
    label.textContent = content;
    return label;
  };

  const nearest = (age) => points.reduce((best, point) => Math.abs(point.age - age) < Math.abs(best.age - age) ? point : best);

  function describe(point, at) {
    const frame = box.getBoundingClientRect();
    const time = new Date(ending - point.age * 1000).toLocaleTimeString('ru-RU');
    const rows = series.map((line, n) => el('p', {}, el('i', { className: `key ${line.color}` }), el('b', { textContent: format(point.values[n]) }), ` ${line.name}`));
    const wide = size > 1 ? `${time}, ${sum ? 'за' : 'в среднем за'} ${size} с` : time;
    tip(frame.left + at, frame.top + frame.height / 2, el('small', { textContent: wide }), ...rows);
  }

  if (!bare) {
    const leave = () => { hover = null; hideTip(); draw(); };
    box.addEventListener('pointermove', (event) => {
      const frame = box.getBoundingClientRect();
      hover = Math.max(0, (1 - (event.clientX - frame.left - EDGE.left) / (frame.width - EDGE.left - EDGE.right)) * (span - 1));
      if (points.length) draw();
    });
    box.addEventListener('pointerleave', leave);
    box.addEventListener('blur', leave);
    box.addEventListener('keydown', (event) => {
      const step = { ArrowLeft: 1, ArrowRight: -1 }[event.key];
      if (!step || !points.length) return;
      event.preventDefault();
      const i = hover == null ? points.length : points.indexOf(nearest(hover));
      hover = points[Math.max(0, Math.min(points.length - 1, i - step))].age;
      draw();
    });
  }
  new ResizeObserver(draw).observe(box);
  return set;
}
