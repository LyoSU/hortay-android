# Hortay — Play Store screenshots

Two HTML + Playwright generators live here:

- **`explore/` — the current one.** It draws the app's screens in HTML from
  fictional demo content and renders the art that is live on Google Play and in
  the repository README: phone and tablet screenshots, the feature graphic and
  the promo video. See [Store art](#store-art-explore) below.
- **`src/` + `screens/` — the earlier one.** It frames real device captures
  with a caption and an optional loupe. Kept for shots that must show the real
  app; the rest of this file from [Output](#output) on describes it.

## Store art (`explore/`)

```bash
cd playstore
npm install && npx playwright install chromium
node explore/build-a-fan.mjs [uk] [en]          # out/a-fan/<lang>/slot-1..5.png, feature.png, strip.png
node explore/build-a-fan-tablet.mjs [uk] [en]   # out/a-fan/<lang>/tablet10/ and tablet7/
node explore/build-video.mjs [lang]             # out/video/<lang>/promo-1080p.mp4, promo-vertical.mp4 (needs ffmpeg)
```

- **Pages:** `a-fan-set.html` (phone set + feature graphic), `a-fan-tablet.html`,
  `video.html`; shared look and post rendering in `fan-kit.css` / `fan-kit.js`.
- **Captions and UI strings:** `a-fan.copy.json`, per language.
- **Demo content:** `demo/manifest.<lang>.json` (fictional channels, posts and
  commenters; format in `demo/schema.json`), loaded by `fan-data.mjs`.
- **Not in the repository:** `explore/out/` (rendered output), `demo/media/`
  (generated avatars and post photos) and `explore/assets/` (Telegram's own
  reaction and sticker artwork — `render-reactions.mjs` and `trim-stickers.py`
  turn the animations into stills). A missing demo image falls back to a
  stand-in gradient; the `assets/reactions` and `assets/stickers` folders must
  exist for the build to run.

## Output

- `build/<lang>/<id>.png` — 1080×1920 phone screenshots, one per slot.
- `build/<lang>/feature.png` — 1024×500 feature graphic.

`uk` is the primary set (most listing traffic is Ukrainian); `en` is the default
listing.

## Build

```bash
cd playstore
npm install
npx playwright install chromium
npm run build           # render HTML, then screenshot to PNG
```

`npm run preview` serves the folder on `localhost:4173` so you can iterate in
the browser (open `build/<lang>/<id>.html`) without re-shooting PNGs. The
capture step prints layout warnings — loupe too soft or too wide, crop clamped,
caption shrunk — with the file they came from.

## Editing

- **Copy:** `i18n/<lang>.json`, one `{ "title", "subtitle" }` per slot `key`,
  plus `feature`. `\n` in `title` = line break; titles are laid out on two lines.
- **Slots and per-screen options:** `screens/screens.json` (reference below).
- **Captures:** `screens/photos/`. Real captures are 1080×2340 (Galaxy S25),
  with the status bar.
- **Visual style:** `src/styles.css` (canvases, frame, caption, loupe, feature).
- **Layout logic:** `src/layout.js` (crop, caption fit, loupe placement).
- **Add a language:** drop `i18n/<lang>.json` with the same keys.

Captions fit themselves: a title that would wrap past its two lines, or a
caption that would come within 56 px of the frame, is shrunk, and then every
screen of that language is re-laid at the smallest title size so the set stays
uniform. Long `de` / `uk` strings therefore never collide with the frame — but
check that the shrunk size still reads at thumbnail size (~180 px wide).

## `screens/screens.json`

```json
{
  "screens": [
    {
      "id": "02-quiet",
      "key": "quiet",
      "photo": "02-quiet.png",
      "canvas": "light",
      "crop": { "offset": 96 },
      "loupe": { "rect": [40, 820, 620, 120], "zoom": 1.8 }
    }
  ],
  "feature": { "photo": "01-feed.png", "crop": "top" }
}
```

`screens` is ordered as uploaded; Play takes 2–8. Adding slot 6–8 is a new
entry here plus its `key` in every `i18n/*.json`.

| Field | Required | Meaning |
|---|---|---|
| `id` | yes | Output file name, `NN-name`. |
| `key` | yes | Copy key in `i18n/<lang>.json`. |
| `photo` | yes | File in `screens/photos/`. Any size; scaled to the frame width, aspect kept. |
| `canvas` | no | `"light"` (lavender, default) or `"dark"` (deep slate-indigo, light text). Use `dark` for captures of the app's dark theme. |
| `crop` | no | Which part of the tall capture sits in the frame. `"top"` (default) shows it from its first row, status bar included. `"bottom"` shows its lowest part. `{ "offset": N }` scrolls N **capture pixels** off the top. Clamped so the window never runs past the image end (a warning says so). |
| `loupe` | no | Enlarged floating cutout so small in-feed details (badges, "Also forwarded by …", series counters) stay readable in thumbnails. |
| `loupe.rect` | with loupe | `[x, y, w, h]` of the source rectangle in **capture pixels** (independent of `crop`). |
| `loupe.zoom` | no | Magnification relative to how the rectangle looks in the frame (default `1.6`). A 1080-wide capture stays crisp up to ~1.8; above that the build warns it upsamples. |
| `loupe.at` | no | `[x, y]` canvas position of the loupe's top-left corner. Default: centred over its source in the frame, clamped 40 px inside the canvas. |
| `camera` | no | `false` hides the punch-hole. It is drawn only when the capture is shown from its top (`crop` `"top"` / offset 0), where the status bar is. |

`feature` takes `photo`, `crop`, `canvas` and `camera` the same way; its copy
is the `feature` key.

## Layout notes

- **Screens:** caption top-left from y=124, frame top at y=612 (784 px wide,
  bleeding off the bottom). Geometry lives in custom properties on `.canvas`
  in `styles.css`; `layout.js` reads them from there.
- **Feature graphic:** left ~46% wordmark + headline + subtitle; centre
  x 471–635 left empty (Play overlays a play button there when the listing
  has a video); right ~38% the top of the frame with the hero capture. No big
  app icon — Play shows the icon beside the graphic.
- Brand periwinkle only (`#5A5BA8` / `#C2C0FF`). No Telegram blue, no Telegram
  logo.
- Fonts: Manrope (Google Fonts) for captions; the wordmark uses the app's own
  Plus Jakarta Sans from `src/fonts/` (Latin only, so not for captions).
