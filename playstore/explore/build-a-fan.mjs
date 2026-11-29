// Renders the production "Віяло" set: out/a-fan/<lang>/slot-1..5.png, feature.png,
// strip.png and strip-thumb.png (180 px slots). Media that the demo generator has not
// produced yet falls back to the stand-in gradients; re-run to pick up new files.
// Every frame carries one Telegram sticker accent; out/a-fan/<lang>/clean/ holds the same set without them.
// Usage: node build-a-fan.mjs [uk] [en]
import { chromium } from '../node_modules/playwright/index.mjs';
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { data, here } from './fan-data.mjs';

const langs = process.argv.slice(2).length ? process.argv.slice(2) : ['uk', 'en'];

async function renderPage(d) {
  const page = await browser.newPage({ viewport: { width: 5400, height: 2500 } });
  page.on('pageerror', (e) => console.error('pageerror', e.message));
  await page.goto(pathToFileURL(path.join(here, 'a-fan-set.html')).href);
  // Load the caption fonts before render(): it sizes the titles and seats the stickers under them.
  await page.evaluate(() => Promise.all(['800 100px Geologica', '500 40px Geologica', '600 20px Inter', '600 20px Jakarta'].map((f) => document.fonts.load(f, 'Ab Ці'))));
  await page.evaluate((x) => window.render(x), d);
  await page.evaluate(() => document.fonts.ready);
  const size = await page.evaluate(() => window.fitTitles());
  // Wait for every background image (avatars, photos, reaction art, stickers).
  await page.evaluate(async () => {
    const urls = [...document.querySelectorAll('*')].map((e) => getComputedStyle(e).backgroundImage).filter((b) => b.startsWith('url(')).map((b) => b.slice(5, -2));
    await Promise.all([...new Set(urls)].map((u) => new Promise((r) => { const i = new Image(); i.onload = i.onerror = r; i.src = u; })));
  });
  await page.waitForTimeout(500);
  return { page, size };
}

const browser = await chromium.launch();
for (const lang of langs) {
  const out = path.join(here, 'out', 'a-fan', lang);
  fs.mkdirSync(out, { recursive: true });
  const d = data(lang);
  const { page, size } = await renderPage(d);
  for (let i = 0; i < 5; i++) await page.screenshot({ path: path.join(out, `slot-${i + 1}.png`), clip: { x: i * 1080, y: 0, width: 1080, height: 1920 } });
  await page.screenshot({ path: path.join(out, 'feature.png'), clip: { x: 0, y: 2000, width: 1024, height: 500 } });
  const missing = [...Object.entries(d.avatars), ...Object.entries(d.posts)].filter(([, v]) => !v).map(([k]) => k);
  const audit = await page.evaluate(() => window.audit());
  console.log(lang, 'title', size + 'px', 'missing:', missing.join(' ') || 'none', 'overflow:', audit.join(' | ') || 'none');
  await page.close();

  // Clean variant: the same set without the sticker accents.
  const clean = path.join(out, 'clean');
  fs.mkdirSync(clean, { recursive: true });
  const v = await renderPage({ ...d, decor: false });
  for (let i = 0; i < 5; i++) await v.page.screenshot({ path: path.join(clean, `slot-${i + 1}.png`), clip: { x: i * 1080, y: 0, width: 1080, height: 1920 } });
  await v.page.screenshot({ path: path.join(clean, 'feature.png'), clip: { x: 0, y: 2000, width: 1024, height: 500 } });
  await v.page.close();
  fs.rmSync(path.join(out, 'decor'), { recursive: true, force: true });

  for (const [name, w, gap, rad, pad] of [['strip', 1080, 48, 36, 64], ['strip-thumb', 180, 8, 6, 12]]) {
    const h = Math.round(w * 1920 / 1080);
    const html = `<!doctype html><body style="margin:0;background:#ECEAF4;display:flex;gap:${gap}px;padding:${pad}px;width:max-content">${[1, 2, 3, 4, 5].map((n) => `<img src="slot-${n}.png" style="width:${w}px;height:${h}px;border-radius:${rad}px;display:block">`).join('')}</body>`;
    const f = path.join(out, `${name}.html`);
    fs.writeFileSync(f, html);
    const p = await browser.newPage({ viewport: { width: 5 * w + 4 * gap + 2 * pad, height: h + 2 * pad } });
    await p.goto(pathToFileURL(f).href);
    await p.waitForLoadState('load');
    await p.screenshot({ path: path.join(out, `${name}.png`) });
    await p.close();
    fs.unlinkSync(f);
  }
}
await browser.close();
