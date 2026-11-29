/*
 * Capture: build/<lang>/*.html → build/<lang>/*.png
 *   phone screens 1080×1920, feature.html 1024×500, deviceScaleFactor=1.
 * Google Play wants a real 1080×1920 PNG; do NOT enable deviceScaleFactor>1
 * — that produces 2160×3840 and Play's uploader downscales lossy.
 *
 * Two passes per language: pass 1 lets src/layout.js fit each title on its
 * own, pass 2 re-lays every screen at the smallest fitted size so the whole
 * set shares one title size. Layout warnings are printed with the file name.
 */

import { chromium } from 'playwright';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(__dirname, '..');
const buildDir = path.join(root, 'build');

async function listLangDirs() {
  const entries = await fs.readdir(buildDir, { withFileTypes: true });
  return entries.filter((e) => e.isDirectory()).map((e) => e.name);
}

const isFeature = (f) => f === 'feature.html';
const viewportFor = (f) =>
  isFeature(f) ? { width: 1024, height: 500 } : { width: 1080, height: 1920 };

async function load(page, file, hash = '') {
  await page.setViewportSize(viewportFor(path.basename(file)));
  // about:blank first: navigating to the same file with only a new #hash
  // would not reload the page and layout.js would not run again.
  await page.goto('about:blank');
  await page.goto('file://' + file + hash, { waitUntil: 'networkidle' });
  await page.waitForFunction(() => window.__layoutDone === true, null, { timeout: 15000 });
  return page.evaluate(() => ({
    warnings: window.__layoutWarnings ?? [],
    titleSize: window.__titleSize,
  }));
}

async function main() {
  const langs = await listLangDirs();
  if (langs.length === 0) {
    console.error('No build/<lang>/ directories. Run `npm run render` first.');
    process.exit(1);
  }

  const browser = await chromium.launch();
  const context = await browser.newContext({
    viewport: { width: 1080, height: 1920 },
    deviceScaleFactor: 1,
  });
  const page = await context.newPage();

  let total = 0;
  for (const lang of langs) {
    const langDir = path.join(buildDir, lang);
    const files = (await fs.readdir(langDir)).filter((f) => f.endsWith('.html')).sort();
    const screens = files.filter((f) => !isFeature(f));

    // Pass 1: fit each title alone.
    let shared = Infinity;
    for (const f of screens) {
      const { titleSize } = await load(page, path.join(langDir, f));
      shared = Math.min(shared, titleSize);
    }

    // Pass 2: lay out at the shared size and shoot.
    for (const f of files) {
      const hash = !isFeature(f) && Number.isFinite(shared) ? `#title=${shared}` : '';
      const { warnings } = await load(page, path.join(langDir, f), hash);
      for (const w of warnings) console.warn(`  ! ${lang}/${f}: ${w}`);
      await page.waitForTimeout(100);
      const out = path.join(langDir, f.replace('.html', '.png'));
      await page.screenshot({ path: out, omitBackground: false, type: 'png' });
      total++;
    }
    console.log(`  ✓ ${lang}/  ${files.length} PNG (title ${shared}px)`);
  }

  await browser.close();
  console.log(`Captured ${total} PNG file(s).`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
