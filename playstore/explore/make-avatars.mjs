// Draws the minimalist channel logos (design_notes, city_alerts, music_notes, city_explainer)
// as 1024×1024 PNGs; morning_digest and day_hikes come from the image generator, not from here:
// demo/media/avatars/<key>.<lang>.png for uk and en, and <key>.png = the uk one.
// Text is centred on its measured ink box, not on font metrics, so caps and lowercase
// sit optically in the middle of the circle the app crops to.
// Usage: node make-avatars.mjs
import { chromium } from '../node_modules/playwright/index.mjs';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const outDir = path.join(here, '..', 'demo', 'media', 'avatars');

// One spec per key; `t` maps a language to its letters. Colours come from the manifest spec.
const SPECS = {
  design_notes: { bg: '#2F5BFF', fg: '#FFFFFF', accent: '#FF6B4A', font: '800 {s}px Onest', track: -0.045, width: 0.66,
    t: { uk: [['С', 0], ['.', 1], ['D', 0]], en: [['Re', 0], [':', 1], ['UI', 0]] } },
  city_alerts: { bg: '#1DB98A', fg: '#FFFFFF', font: '700 {s}px Oswald', track: 0.0, width: 0.5, bar: true, square: true,
    t: { uk: [['КЦ', 0]], en: [['MtT', 0]] } },
  // One mark for both languages; stacked lettering turned to texture at 40 px.
  // Options a/b/c go to out/avatars/khmarodriap-*.png; MARK picks the shipped one.
  city_explainer: { bg: '#C65D3B', fg: '#FFF4E0', font: '900 {s}px Unbounded', mark: 'a', t: { uk: null, en: null } },
  music_notes: { bg: '#FF4FA0', fg: '#111111', font: '900 {s}px Unbounded', track: -0.03, width: 0.7, rot: -6,
    t: { uk: [['ВУХО', 0]], en: [['1-TAKE', 0]] } },
};

const html = `<!doctype html><html><head><meta charset="utf-8">
<link href="https://fonts.googleapis.com/css2?family=Onest:wght@800&family=Oswald:wght@700&family=Unbounded:wght@900&display=block" rel="stylesheet">
</head><body style="margin:0"><canvas id="c" width="1024" height="1024"></canvas>
<p style="font:800 10px Onest">СDRe</p><p style="font:700 10px Oswald">КЦMtT</p><p style="font:900 10px Unbounded">ВУХО1-TAKE</p></body></html>`;

// Runs in the page: draws one avatar and returns a PNG data URL.
function draw(spec, lang) {
  const N = 1024, c = document.getElementById('c'), g = c.getContext('2d');
  g.clearRect(0, 0, N, N);
  g.fillStyle = spec.bg; g.fillRect(0, 0, N, N);
  const font = (s) => spec.font.replace('{s}', s);
  // Ink box of a run of segments at size s (letter-spacing applied).
  const measure = (segs, s) => {
    g.font = font(s); g.letterSpacing = spec.track * s + 'px';
    let w = 0, asc = 0, desc = 0, left = null;
    const parts = segs.map(([txt, acc]) => {
      const m = g.measureText(txt);
      if (left === null) left = m.actualBoundingBoxLeft;
      const p = { txt, acc, x: w, m };
      w += m.width; asc = Math.max(asc, m.actualBoundingBoxAscent); desc = Math.max(desc, m.actualBoundingBoxDescent);
      return p;
    });
    const last = parts[parts.length - 1];
    // drop the trailing letter-spacing from the ink width
    const inkW = last.x + last.m.actualBoundingBoxRight + left;
    return { parts, inkW, asc, desc, left };
  };
  const fit = (segs, target) => { let s = 400; while (measure(segs, s).inkW > target && s > 40) s -= 2; return s; };
  const run = (segs, s, cx, cy) => {
    const r = measure(segs, s);
    const x0 = cx - r.inkW / 2 + r.left, base = cy + (r.asc - r.desc) / 2;
    for (const p of r.parts) { g.fillStyle = p.acc ? spec.accent : spec.fg; g.fillText(p.txt, x0 + p.x, base); }
    return { r, x0, base };
  };

  if (spec.mark) {
    const fg = spec.fg, bg = spec.bg; g.fillStyle = fg;
    const cloud = (cx, cy, k) => { // three-bump cloud on a flat base
      g.beginPath();
      g.arc(cx - 95 * k, cy + 10 * k, 70 * k, 0, Math.PI * 2);
      g.arc(cx + 5 * k, cy - 35 * k, 105 * k, 0, Math.PI * 2);
      g.arc(cx + 110 * k, cy + 15 * k, 65 * k, 0, Math.PI * 2);
      g.roundRect(cx - 165 * k, cy + 10 * k, 340 * k, 70 * k, 35 * k);
    };
    if (spec.mark === 'a') {
      // Tower with three diagonal scratches through its top.
      g.beginPath(); g.roundRect(392, 230, 240, 580, 26); g.fill();
      g.strokeStyle = bg; g.lineWidth = 44; g.lineCap = 'butt';
      for (const y of [330, 420, 510]) { g.beginPath(); g.moveTo(360, y + 70); g.lineTo(664, y - 50); g.stroke(); }
    } else if (spec.mark === 'b') {
      // Heavy Х with a cloud bitten out of its upper-right arm.
      g.font = font(640); g.letterSpacing = '0px'; g.textBaseline = 'alphabetic';
      const m = g.measureText('Х');
      g.fillText('Х', N / 2 - (m.actualBoundingBoxRight - m.actualBoundingBoxLeft) / 2 + m.actualBoundingBoxLeft, N / 2 + (m.actualBoundingBoxAscent - m.actualBoundingBoxDescent) / 2);
      g.fillStyle = bg; cloud(700, 330, 1.15); g.fill();
    } else {
      // A tower whose spire pierces a cloud.
      cloud(N / 2, 430, 1.55); g.fill();
      g.strokeStyle = bg; g.lineWidth = 34; g.lineJoin = 'round';
      const tower = () => { g.beginPath(); g.moveTo(512, 170); g.lineTo(600, 330); g.lineTo(600, 830); g.lineTo(424, 830); g.lineTo(424, 330); g.closePath(); };
      tower(); g.stroke(); tower(); g.fill();
    }
    return c.toDataURL('image/png');
  }
  const t = spec.t[lang];
  g.textBaseline = 'alphabetic';
  if (spec.rot) { g.translate(N / 2, N / 2); g.rotate(spec.rot * Math.PI / 180); g.translate(-N / 2, -N / 2); }
  const s = fit(t, N * spec.width);
  let cy = N / 2 + N * 0.005;
  const gap = N * 0.045, bh = N * 0.03;
  if (spec.bar) cy -= (gap + bh) / 2;
  const { r, base } = run(t, s, N / 2, cy);
  if (spec.bar) {
    g.fillStyle = spec.fg; const bw = r.inkW;
    g.beginPath(); g.roundRect(N / 2 - bw / 2, base + r.desc + gap, bw, bh, bh / 2); g.fill();
  }
  g.setTransform(1, 0, 0, 1, 0, 0);
  return c.toDataURL('image/png');
}

const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: 1100, height: 1100 } });
await page.setContent(html);
await page.evaluate(() => document.fonts.ready);
await page.waitForTimeout(500);
const render = (spec, lang) => page.evaluate(([f, s, l]) => { eval(`window.__d = ${f}`); return window.__d(s, l); }, [draw.toString(), spec, lang]);
fs.mkdirSync(path.join(here, 'out', 'avatars'), { recursive: true });
for (const m of ['a', 'b', 'c']) {
  const url = await render({ ...SPECS.city_explainer, mark: m }, 'uk');
  fs.writeFileSync(path.join(here, 'out', 'avatars', `khmarodriap-${m}.png`), Buffer.from(url.split(',')[1], 'base64'));
}
for (const [key, spec] of Object.entries(SPECS)) {
  for (const lang of ['uk', 'en']) {
    const url = await render(spec, lang);
    const buf = Buffer.from(url.split(',')[1], 'base64');
    fs.writeFileSync(path.join(outDir, `${key}.${lang}.png`), buf);
    if (lang === 'uk') fs.writeFileSync(path.join(outDir, `${key}.png`), buf);
  }
}
await browser.close();
console.log('ok');
