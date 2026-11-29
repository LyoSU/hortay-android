// Renders one still per Telegram animated emoji (assets/reactions/<cp>.json, gunzipped .tgs
// from the AnimatedEmojies set) to a transparent 256 px PNG, assets/reactions/<cp>.png.
// The art is EmojiCenterAnimations (closest to the flat, outlined static icon the app
// draws in a chip); it sits small inside its 512 canvas, so each still is trimmed to the
// artwork's bounds and re-centred. FRAME picks the pose: 0 is the neutral first frame.
// Usage: node render-reactions.mjs [--sheet]   (--sheet also writes out/reactions-sheet.png
// with frames 0 / mid / last side by side, to choose a pose)
import { chromium } from '../node_modules/playwright/index.mjs';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
// An optional directory argument renders candidates elsewhere (e.g. to compare sets).
const dir = process.argv.slice(2).find((a) => !a.startsWith('--')) || path.join(here, 'assets', 'reactions');
const FRAME = {}; // per-file pose override; FRAME=mid|last|<n> env sets the default
const sheet = process.argv.includes('--sheet');
// Output size; stickers use SIZE=512 (node render-reactions.mjs assets/stickers).
const OUT = +process.env.SIZE || 256;

const browser = await chromium.launch();
// DSF=2 renders stickers at 1024 px (crisp at accent size).
const page = await browser.newPage({ viewport: { width: 1024, height: 1024 }, deviceScaleFactor: +process.env.DSF || 1 });
await page.setContent(`<!doctype html><body style="margin:0;background:transparent"><div id="a" style="position:absolute;left:256px;top:256px;width:512px;height:512px"></div>
<script src="https://cdnjs.cloudflare.com/ajax/libs/bodymovin/5.12.2/lottie.min.js"></script></body>`);
await page.waitForFunction(() => window.lottie);
page.on('console', (m) => console.log('page:', m.text()));
const files = fs.readdirSync(dir).filter((f) => f.endsWith('.json'));
const still = async (data, which) => page.evaluate(([d, w]) => new Promise((res) => {
  const el = document.getElementById('a'); el.innerHTML = '';
  const anim = window.lottie.loadAnimation({ container: el, renderer: 'svg', loop: false, autoplay: false, animationData: d });
  let done = false;
  const go = () => {
    if (done) return; done = true;
    // Some art (🫡) reaches past the 512 composition; let it draw outside instead of clipping.
    try {
      const svg = el.querySelector('svg'); if (svg) svg.style.overflow = 'visible';
      const last = anim.totalFrames - 1;
      anim.goToAndStop(w === 'last' ? last : w === 'mid' ? Math.round(last / 2) : (typeof w === 'number' ? w : 0), true);
    } catch (e) { console.log('lottie error', e.message); }
    const last = anim.totalFrames - 1;
    requestAnimationFrame(() => res(last));
  };
  // DOMLoaded can fire before the listener is attached for some files; fall back after 1.5 s.
  anim.addEventListener('DOMLoaded', go);
  setTimeout(go, 1500);
}), [data, which]);
// Crops a 1024 px still to the artwork's alpha bounds (square, 4% margin) and scales to 256.
const tool = await browser.newPage();
const trim = (b64) => tool.evaluate((src) => new Promise((res) => {
  const im = new Image();
  im.onload = () => {
    const c = document.createElement('canvas'); c.width = im.width; c.height = im.height;
    const g = c.getContext('2d'); g.drawImage(im, 0, 0);
    const d = g.getImageData(0, 0, c.width, c.height).data;
    let x0 = c.width, y0 = c.height, x1 = 0, y1 = 0;
    for (let y = 0; y < c.height; y++) for (let x = 0; x < c.width; x++) if (d[(y * c.width + x) * 4 + 3] > 8) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y; }
    const side = Math.max(x1 - x0, y1 - y0) * 1.08, cx = (x0 + x1) / 2, cy = (y0 + y1) / 2;
    const o = document.createElement('canvas'); o.width = o.height = OUT;
    o.getContext('2d').drawImage(c, cx - side / 2, cy - side / 2, side, side, 0, 0, OUT, OUT);
    res(o.toDataURL('image/png'));
  };
  im.src = 'data:image/png;base64,' + src;
}), b64);
const shots = [];
files.sort();
if (sheet) console.log(files.join(' '));
for (const f of files) {
  console.log('render', f);
  const cp = f.replace('.json', '');
  const data = JSON.parse(fs.readFileSync(path.join(dir, f), 'utf8'));
  const envFrame = process.env.FRAME && (isNaN(process.env.FRAME) ? process.env.FRAME : +process.env.FRAME);
  await still(data, FRAME[cp] || envFrame || 0);
  // Stickers: NOTRIM=1 clips a padded box round the 512 composition (art can spill past it); trim-stickers.py then crops to the art.
  if (process.env.NOTRIM) { await page.screenshot({ path: path.join(dir, `${cp}.png`), omitBackground: true, clip: { x: 160, y: 160, width: 704, height: 704 } }); continue; }
  const raw = (await page.screenshot({ omitBackground: true })).toString('base64');
  fs.writeFileSync(path.join(dir, `${cp}.png`), Buffer.from((await trim(raw)).split(',')[1], 'base64'));
  if (sheet) for (const w of [0, 'mid', 'last']) { await still(data, w); shots.push(`data:image/png;base64,${(await page.screenshot({ omitBackground: true })).toString('base64')}`); }
}
if (sheet) {
  const p = await browser.newPage({ viewport: { width: 3 * 140, height: files.length * 140 } });
  await p.setContent(`<body style="margin:0;display:grid;grid-template-columns:repeat(3,140px);background:#fff">${shots.map((s) => `<img src="${s}" style="width:130px;margin:5px">`).join('')}</body>`);
  await p.screenshot({ path: path.join(dir === path.join(here, 'assets', 'reactions') ? path.join(here, 'out') : dir, 'reactions-sheet.png') });
}
await browser.close();
console.log(files.length, 'stills');
