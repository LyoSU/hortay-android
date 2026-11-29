// Loads one language's demo data for the store-art pages (a-fan-set.html, video.html): copy,
// manifest channels / posts / commenters, avatar + photo + reaction-art + sticker file URLs.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

export const here = path.dirname(fileURLToPath(import.meta.url));
const demo = path.join(here, '..', 'demo');
const copy = JSON.parse(fs.readFileSync(path.join(here, 'a-fan.copy.json'), 'utf8'));

export function data(lang) {
  const m = JSON.parse(fs.readFileSync(path.join(demo, `manifest.${lang}.json`), 'utf8'));
  const url = (rel) => (rel && fs.existsSync(path.join(demo, rel)) ? pathToFileURL(path.join(demo, rel)).href : null);
  const avatars = {};
  // Prefer the per-language typographic avatar (<key>.<lang>.png) over the shared file.
  for (const x of [...m.channels, ...m.commenters]) {
    const f = x.avatar && x.avatar.file;
    avatars[x.key] = (f && url(f.replace(/\.png$/, `.${lang}.png`))) || url(f);
  }
  const posts = {};
  for (const p of m.posts) for (const md of p.media || []) posts[md.file.split('/').pop()] = url(md.file);
  // Telegram's own reaction artwork (EmojiCenterAnimations stills) and sticker stills.
  const dirUrls = (d) => Object.fromEntries(fs.readdirSync(path.join(here, 'assets', d)).filter((f) => f.endsWith('.png') && !f.includes('sheet')).map((f) => [f.replace('.png', ''), pathToFileURL(path.join(here, 'assets', d, f)).href]));
  const reactionArt = dirUrls('reactions');
  return {
    copy: copy[lang], ui: copy[lang].ui, text: copy[lang].text, comments: copy[lang].comments, avatars, posts,
    reactionArt, stickers: dirUrls('stickers'), decor: true,
    channels: Object.fromEntries(m.channels.map((c) => [c.key, c])),
    commenters: Object.fromEntries(m.commenters.map((c) => [c.key, c.display_name])),
    postsById: Object.fromEntries(m.posts.map((p) => [p.id, p])),
  };
}
