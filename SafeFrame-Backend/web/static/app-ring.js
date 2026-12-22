/* The app's TimeRing as an SVG string (SharedUiComponents.kt), for the demo and the home page. */
/* global window */
(function () {
  'use strict';

  const mix = (a, b, t) => `rgb(${a.map((v, i) => Math.round(v + (b[i] - v) * t)).join(' ')})`;
  /** TimeRing: twelve ticks, a soft wide halo, the arc from sand to terracotta, a lamp at its head. */
  window.SafeFrameRing = function ring(fraction, cls, thick) {
    const p = Math.max(0, Math.min(1, fraction));
    const w = thick || 18;
    const at = (t, r) => { const a = t * Math.PI * 2 - Math.PI / 2; return [126 + Math.cos(a) * r, 126 + Math.sin(a) * r]; };
    const pt = (t, r) => at(t, r).map((v) => v.toFixed(2)).join(' ');
    let ticks = '';
    for (let i = 0; i < 12; i++) ticks += `M${pt(i / 12, 117)}L${pt(i / 12, 125)}`;
    let arc = '';
    const n = Math.max(1, Math.round(p * 48));
    if (p > 0.004) {
      for (let i = 0; i < n; i++) {
        const a = (p * i) / n;
        const b = Math.min(p, (p * (i + 1)) / n + 0.003);
        arc += `<path d="M${pt(a, 101)}A101 101 0 0 1 ${pt(b, 101)}" stroke="${mix([233, 211, 170], [201, 111, 79], (i + 1) / n)}" stroke-width="${w}"${i === 0 || i === n - 1 ? ' stroke-linecap="round"' : ''}/>`;
      }
      const [x, y] = at(p, 101);
      const halo = p >= 0.999 ? '<circle cx="126" cy="126" r="101" class="ring__halo"/>' : `<path d="M${pt(0, 101)}A101 101 0 ${p > 0.5 ? 1 : 0} 1 ${pt(p, 101)}" class="ring__halo"/>`;
      arc = `${halo}${arc}<circle cx="${x.toFixed(1)}" cy="${y.toFixed(1)}" r="${w * 1.35}" class="ring__glow"/><circle cx="${x.toFixed(1)}" cy="${y.toFixed(1)}" r="${w / 2}" class="ring__head"/><circle cx="${x.toFixed(1)}" cy="${y.toFixed(1)}" r="${w / 4.2}" class="ring__lamp"/>`;
    }
    return `<svg class="ring ${cls || ''}" viewBox="0 0 252 252" aria-hidden="true"><path d="${ticks}" class="ring__tick"/><circle cx="126" cy="126" r="101" class="ring__trk" stroke-width="${w}"/>${arc}</svg>`;
  };
})();
