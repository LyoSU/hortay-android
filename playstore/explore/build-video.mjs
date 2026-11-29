// Renders the promo video from video.html, deterministically: for every frame n it calls
// window.seek(n * 1000 / 60) and screenshots the page; the PNGs are piped to ffmpeg (H.264,
// yuv420p, crf 16, preset slow, +faststart, no audio).
// Output: out/video/<lang>/promo-1080p.mp4 (1920×1080), promo-vertical.mp4 (1080×1920),
// frames.jpg (12-frame contact sheet of the landscape cut).
// Usage: node build-video.mjs [lang] [--only land|vert] [--stills t1,t2,…]
//   --stills writes PNGs at those times (ms) to out/video/<lang>/stills/ instead of encoding.
import { chromium } from '../node_modules/playwright/index.mjs';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { data, here } from './fan-data.mjs';

const args = process.argv.slice(2);
const lang = args.find((a) => !a.startsWith('--') && !/^[\d,]+$/.test(a)) || 'uk';
const opt = (k) => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : null; };
const only = opt('--only');
const stills = opt('--stills');
const FPS = 60;
const out = path.join(here, 'out', 'video', lang);
fs.mkdirSync(out, { recursive: true });

const d = data(lang);
const json = (p) => JSON.parse(fs.readFileSync(p, 'utf8'));
const sdir = path.join(here, 'assets', 'stickers');
d.lottie = {
  stickers: Object.fromEntries(fs.readdirSync(sdir).filter((f) => f.endsWith('.json')).map((f) => [f.replace('.json', ''), json(path.join(sdir, f))])),
  reactions: { '2764': json(path.join(here, 'assets', 'reactions', '2764.json')) },
};

const browser = await chromium.launch();
for (const layout of only ? [only] : ['land', 'vert']) {
  const [W, H] = layout === 'land' ? [1920, 1080] : [1080, 1920];
  const page = await browser.newPage({ viewport: { width: W, height: H } });
  page.on('pageerror', (e) => console.error('pageerror', e.message));
  page.on('console', (m) => { if (m.type() === 'error') console.error('console', m.text()); });
  await page.goto(pathToFileURL(path.join(here, 'video.html')).href);
  await page.waitForFunction(() => window.lottie);
  await page.evaluate(() => Promise.all(['800 100px Geologica', '500 40px Geologica', '600 20px Inter', '400 20px Inter', '800 20px Jakarta', '20px "Noto Color Emoji"'].map((f) => document.fonts.load(f, 'Ab Ці 😅'))));
  const { duration } = await page.evaluate(([x, l]) => window.init(x, l), [d, layout]);
  await page.evaluate(() => document.fonts.ready);
  await page.evaluate(async () => {
    const urls = [...document.querySelectorAll('*')].map((e) => getComputedStyle(e).backgroundImage).filter((b) => b.startsWith('url(')).map((b) => b.slice(5, -2));
    const imgs = [...document.images].map((i) => i.src);
    await Promise.all([...new Set([...urls, ...imgs])].map((u) => new Promise((r) => { const i = new Image(); i.onload = i.onerror = r; i.src = u; })));
  });
  // Sample the dissolving post's pixels for the dust.
  const rect = await page.evaluate(() => window.prepDissolve());
  const shot = (await page.screenshot({ clip: { x: rect.x, y: rect.y, width: rect.w, height: rect.h } })).toString('base64');
  const cells = await page.evaluate(([b, r]) => window.setDissolve(b, r), [shot, rect]);
  const frames = Math.round((duration / 1000) * FPS);
  console.log(lang, layout, `${frames} frames, ${cells} dust cells`);

  if (stills) {
    const dir = path.join(out, 'stills', layout);
    fs.mkdirSync(dir, { recursive: true });
    for (const t of stills.split(',').map(Number)) {
      await page.evaluate((x) => window.seek(x), t);
      await page.screenshot({ path: path.join(dir, `${String(t).padStart(5, '0')}.png`) });
    }
    await page.close();
    continue;
  }

  const file = path.join(out, layout === 'land' ? 'promo-1080p.mp4' : 'promo-vertical.mp4');
  const ff = spawn('ffmpeg', ['-y', '-hide_banner', '-loglevel', 'error', '-f', 'image2pipe', '-framerate', String(FPS), '-c:v', 'png', '-i', '-',
    '-an', '-c:v', 'libx264', '-preset', 'slow', '-crf', '16', '-pix_fmt', 'yuv420p', '-r', String(FPS), '-movflags', '+faststart', file], { stdio: ['pipe', 'inherit', 'inherit'] });
  const done = new Promise((res, rej) => ff.on('close', (c) => (c ? rej(new Error('ffmpeg ' + c)) : res())));
  const t0 = Date.now();
  for (let n = 0; n < frames; n++) {
    await page.evaluate((x) => window.seek(x), (n * 1000) / FPS);
    const buf = await page.screenshot({ type: 'png' });
    if (!ff.stdin.write(buf)) await new Promise((r) => ff.stdin.once('drain', r));
    if (n % 300 === 0) console.log(`  frame ${n}/${frames} ${((Date.now() - t0) / 1000).toFixed(0)} s`);
  }
  ff.stdin.end();
  await done;
  await page.close();
  console.log('  wrote', path.relative(here, file), (fs.statSync(file).size / 1e6).toFixed(1), 'MB');
  if (layout === 'land') {
    // 12 evenly spaced frames, 4×3.
    await new Promise((res, rej) => spawn('ffmpeg', ['-y', '-hide_banner', '-loglevel', 'error', '-i', file, '-vf', `fps=12/${duration / 1000},scale=480:-1,tile=4x3:padding=6:color=0x222222`, '-frames:v', '1', '-q:v', '3', path.join(out, 'frames.jpg')], { stdio: 'inherit' }).on('close', (c) => (c ? rej(new Error('sheet')) : res())));
  }
}
await browser.close();
