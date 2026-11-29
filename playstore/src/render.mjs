/*
 * Render: i18n JSON × screens.json → build/<lang>/<id>.html (+ feature.html).
 * Reads:  i18n/*.json, screens/screens.json, src/template.html,
 *         src/feature-template.html
 * Writes: build/<lang>/<id>.html (phone screenshots, 1080×1920)
 *         build/<lang>/feature.html (Play Store feature graphic, 1024×500)
 *
 * Per-screen options (canvas, crop, loupe, …) are passed to the page as JSON
 * and applied by src/layout.js once fonts and the capture have loaded.
 * See README.md for the screens.json reference.
 */

import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(__dirname, '..');

const escapeHtml = (s) => s
  .replace(/&/g, '&amp;')
  .replace(/</g, '&lt;')
  .replace(/>/g, '&gt;');

const titleHtml = (s) => escapeHtml(s).replace(/\n/g, '<br>');
const titlePlain = (s) => s.replace(/\n/g, ' ');
// JSON inside <script type="application/json">: only "</" can break out.
const scriptJson = (o) => JSON.stringify(o).replace(/</g, '\\u003c');

const CANVASES = new Set(['light', 'dark']);

function validate(entry, where) {
  if (!entry.key) throw new Error(`${where}: missing "key"`);
  if (!entry.photo) throw new Error(`${where}: missing "photo"`);
  const canvas = entry.canvas ?? 'light';
  if (!CANVASES.has(canvas)) throw new Error(`${where}: canvas must be light|dark`);
  if (entry.loupe) {
    const r = entry.loupe.rect;
    if (!Array.isArray(r) || r.length !== 4 || r.some((n) => typeof n !== 'number')) {
      throw new Error(`${where}: loupe.rect must be [x, y, w, h] in screenshot pixels`);
    }
  }
  return canvas;
}

function fill(tpl, { lang, entry, canvas, copy, id }) {
  const config = {
    crop: entry.crop ?? 'top',
    loupe: entry.loupe ?? null,
    camera: entry.camera ?? true,
  };
  return tpl
    .replaceAll('{{lang}}', lang)
    .replaceAll('{{id}}', id)
    .replaceAll('{{canvas}}', canvas)
    .replaceAll('{{photo}}', entry.photo)
    .replaceAll('{{config}}', scriptJson(config))
    .replaceAll('{{title_plain}}', escapeHtml(titlePlain(copy.title)))
    .replaceAll('{{title}}', titleHtml(copy.title))
    .replaceAll('{{subtitle}}', escapeHtml(copy.subtitle));
}

async function main() {
  const spec = JSON.parse(
    await fs.readFile(path.join(root, 'screens/screens.json'), 'utf8')
  );
  const screens = spec.screens ?? [];
  const template = await fs.readFile(path.join(root, 'src/template.html'), 'utf8');
  const featureTemplate = await fs.readFile(
    path.join(root, 'src/feature-template.html'),
    'utf8'
  );

  const ids = new Set();
  for (const s of screens) {
    if (!/^\d{2}-[a-z0-9-]+$/.test(s.id ?? '')) throw new Error(`bad screen id "${s.id}" (want NN-name)`);
    if (ids.has(s.id)) throw new Error(`duplicate screen id "${s.id}"`);
    ids.add(s.id);
  }
  if (screens.length < 2 || screens.length > 8) {
    console.warn(`  ! ${screens.length} screens — Play accepts 2–8 phone screenshots`);
  }

  const langFiles = (await fs.readdir(path.join(root, 'i18n')))
    .filter((f) => f.endsWith('.json'));

  let count = 0;
  for (const langFile of langFiles) {
    const lang = langFile.replace('.json', '');
    const dict = JSON.parse(
      await fs.readFile(path.join(root, 'i18n', langFile), 'utf8')
    );
    const outDir = path.join(root, 'build', lang);
    // Start clean so renamed/removed slots don't linger as stale PNGs.
    await fs.rm(outDir, { recursive: true, force: true });
    await fs.mkdir(outDir, { recursive: true });

    let made = 0;
    for (const screen of screens) {
      const copy = dict[screen.key];
      if (!copy?.title || !copy?.subtitle) {
        console.warn(`  ! ${lang}: missing copy for "${screen.key}", skipping`);
        continue;
      }
      const canvas = validate(screen, `screens[${screen.id}]`);
      const html = fill(template, { lang, entry: screen, canvas, copy, id: screen.id });
      await fs.writeFile(path.join(outDir, `${screen.id}.html`), html);
      count++;
      made++;
    }

    const feature = spec.feature;
    const featCopy = feature && dict[feature.key ?? 'feature'];
    if (feature && featCopy?.title && featCopy?.subtitle) {
      const entry = { key: 'feature', ...feature };
      const canvas = validate(entry, 'feature');
      const html = fill(featureTemplate, { lang, entry, canvas, copy: featCopy, id: 'feature' });
      await fs.writeFile(path.join(outDir, 'feature.html'), html);
      count++;
      console.log(`  ✓ ${lang}/  (${made} screens + feature)`);
    } else {
      console.warn(`  ! ${lang}: missing "feature" copy, banner skipped`);
      console.log(`  ✓ ${lang}/  (${made} screens)`);
    }
  }
  console.log(`Rendered ${count} HTML file(s) into build/`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
