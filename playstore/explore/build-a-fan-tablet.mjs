// Renders the landscape tablet set of the "Віяло" screenshots from a-fan-tablet.html:
//   out/a-fan/<lang>/tablet10/slot-1..5.png  2560×1440 (device scale 1)
//   out/a-fan/<lang>/tablet7/slot-1..5.png   1920×1080 (the same layout at device scale 0.75)
//   out/a-fan/<lang>/tablet10/sheet.jpg      contact sheet of the five 10-inch slots
// Prints each file's pixel size and byte size, and the page's overflow audit.
// Usage: node build-a-fan-tablet.mjs [uk] [en]
import { chromium } from '../node_modules/playwright/index.mjs';
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { data, here } from './fan-data.mjs';

const langs = process.argv.slice(2).length ? process.argv.slice(2) : ['uk', 'en'];
const W = 2560, H = 1440;
const SIZES = [['tablet10', 1], ['tablet7', 0.75]];

async function renderPage(d, scale) {
  const page = await browser.newPage({ viewport: { width: 5 * W, height: H }, deviceScaleFactor: scale });
  page.on('pageerror', (e) => console.error('pageerror', e.message));
  await page.goto(pathToFileURL(path.join(here, 'a-fan-tablet.html')).href);
  await page.evaluate(() => Promise.all(['800 100px Geologica', '500 40px Geologica', '600 20px Inter', '600 20px Jakarta'].map((f) => document.fonts.load(f, 'Ab Ці'))));
  await page.evaluate((x) => window.render(x), d);
  await page.evaluate(() => document.fonts.ready);
  const size = await page.evaluate(() => window.fitTitles());
  await page.evaluate(async () => {
    const urls = [...document.querySelectorAll('*')].map((e) => getComputedStyle(e).backgroundImage).filter((b) => b.startsWith('url(')).map((b) => b.slice(5, -2));
    await Promise.all([...new Set(urls)].map((u) => new Promise((r) => { const i = new Image(); i.onload = i.onerror = r; i.src = u; })));
  });
  await page.waitForTimeout(500);
  return { page, size };
}

// PNG width/height from the IHDR chunk.
const pngSize = (f) => { const b = fs.readFileSync(f); return [b.readUInt32BE(16), b.readUInt32BE(20)]; };

const browser = await chromium.launch();
for (const lang of langs) {
  const d = data(lang);
  for (const [dir, scale] of SIZES) {
    const out = path.join(here, 'out', 'a-fan', lang, dir);
    fs.mkdirSync(out, { recursive: true });
    const { page, size } = await renderPage(d, scale);
    for (let i = 0; i < 5; i++) await page.screenshot({ path: path.join(out, `slot-${i + 1}.png`), clip: { x: i * W, y: 0, width: W, height: H } });
    const audit = await page.evaluate(() => window.audit());
    console.log(lang, dir, 'title', size + 'px', 'audit:', audit.join(' | ') || 'clean');
    await page.close();
    for (let i = 1; i <= 5; i++) {
      const f = path.join(out, `slot-${i}.png`);
      const [w, h] = pngSize(f);
      console.log(`  ${path.relative(here, f)}  ${w}x${h}  ${fs.statSync(f).size} B`);
    }
  }

  // Contact sheet: the five 10-inch slots side by side, downscaled.
  const out = path.join(here, 'out', 'a-fan', lang, 'tablet10');
  const tw = 760, th = Math.round(tw * H / W), gap = 32, pad = 48;
  const html = `<!doctype html><body style="margin:0;background:#ECEAF4;display:flex;gap:${gap}px;padding:${pad}px;width:max-content">${[1, 2, 3, 4, 5].map((n) => `<img src="slot-${n}.png" style="width:${tw}px;height:${th}px;border-radius:14px;display:block">`).join('')}</body>`;
  const f = path.join(out, 'sheet.html');
  fs.writeFileSync(f, html);
  const p = await browser.newPage({ viewport: { width: 5 * tw + 4 * gap + 2 * pad, height: th + 2 * pad } });
  await p.goto(pathToFileURL(f).href);
  await p.waitForLoadState('load');
  await p.screenshot({ path: path.join(out, 'sheet.jpg'), type: 'jpeg', quality: 88 });
  await p.close();
  fs.unlinkSync(f);
  console.log(`  ${path.relative(here, path.join(out, 'sheet.jpg'))}  ${5 * tw + 4 * gap + 2 * pad}x${th + 2 * pad}  ${fs.statSync(path.join(out, 'sheet.jpg')).size} B`);
}
await browser.close();
