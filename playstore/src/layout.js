/*
 * In-page layout pass, run after fonts and the screenshot have loaded.
 *
 *  1. crop   — slide the capture inside the frame ("top" | "bottom" | {offset}),
 *              clamped so the visible window never runs past the image.
 *  2. camera — punch-hole only when the capture starts at its very top
 *              (its status bar is in view); over cropped content it looks fake.
 *  3. fit    — shrink title/subtitle until the caption keeps `--text-gap` of
 *              air above the frame and no title line wraps past its \n breaks.
 *  4. loupe  — enlarged cutout of a screenshot rectangle, placed over its
 *              source by default.
 *
 * Sets `window.__layoutDone = true` for scripts/capture.mjs; problems go to
 * `window.__layoutWarnings` and are printed by the capture step.
 */
(async () => {
  const cfg = JSON.parse(document.getElementById('config').textContent);
  const warnings = [];
  const warn = (m) => { warnings.push(m); console.warn(m); };

  const px = (el, name) => parseFloat(getComputedStyle(el).getPropertyValue(name)) || 0;

  await document.fonts.ready;
  const img = document.querySelector('.shot-img');
  if (!img.complete) await new Promise((r) => { img.onload = r; img.onerror = r; });
  if (!img.naturalWidth) warn(`screenshot failed to load: ${img.src}`);

  const phone = document.querySelector('.phone');
  const screen = document.querySelector('.phone-screen');
  const canvas = phone.parentElement;

  // ---- 1. crop ---------------------------------------------------------
  const scale = screen.clientWidth / img.naturalWidth;   // screenshot px → CSS px
  const canvasH = canvas.clientHeight;
  const screenTop = phone.offsetTop + px(canvas, '--bezel');
  const visibleH = canvasH - screenTop;                  // window down to canvas bottom
  const maxOffset = Math.max(0, img.naturalHeight - visibleH / scale);

  let offset = 0;
  const crop = cfg.crop ?? 'top';
  if (crop === 'bottom') offset = maxOffset;
  else if (typeof crop === 'object' && crop !== null) offset = Number(crop.offset) || 0;
  else if (crop !== 'top') warn(`unknown crop ${JSON.stringify(crop)}, using "top"`);
  if (offset > maxOffset + 0.5) {
    warn(`crop offset ${offset} > max ${Math.floor(maxOffset)} for this capture; clamped`);
    offset = maxOffset;
  }
  img.style.top = `${-offset * scale}px`;

  // ---- 2. camera -------------------------------------------------------
  if (offset === 0 && cfg.camera !== false) phone.classList.add('with-camera');

  // ---- 3. caption fit --------------------------------------------------
  const title = document.querySelector('.title');
  const subtitle = document.querySelector('.subtitle');
  const text = title.parentElement;
  const lines = (cfg.titleLines ?? 2);

  // capture.mjs passes the smallest fitted title size of the whole language
  // set as #title=NN, so every screen of a set shares one title size.
  const forced = /title=(\d+(?:\.\d+)?)/.exec(location.hash);
  if (forced) title.style.fontSize = `${forced[1]}px`;

  const fitTitle = () => {
    // Title must fit in `lines` lines; each authored line must not wrap.
    let size = parseFloat(getComputedStyle(title).fontSize);
    const lh = () => parseFloat(getComputedStyle(title).lineHeight);
    while (size > 40 && title.offsetHeight > lh() * lines + 2) {
      size -= 2;
      title.style.fontSize = `${size}px`;
    }
  };
  const fitSubtitle = (maxLines) => {
    let size = parseFloat(getComputedStyle(subtitle).fontSize);
    const lh = () => parseFloat(getComputedStyle(subtitle).lineHeight);
    while (size > 18 && subtitle.offsetHeight > lh() * maxLines + 2) {
      size -= 1;
      subtitle.style.fontSize = `${size}px`;
    }
  };

  fitTitle();
  fitSubtitle(2);

  if (document.body.classList.contains('shot')) {
    const limit = phone.offsetTop - px(canvas, '--text-gap');
    let guard = 60;
    while (text.offsetTop + text.offsetHeight > limit && guard--) {
      title.style.fontSize = `${parseFloat(getComputedStyle(title).fontSize) - 2}px`;
      subtitle.style.fontSize = `${parseFloat(getComputedStyle(subtitle).fontSize) - 1}px`;
    }
    if (guard <= 0) warn('caption still collides with the frame after shrinking');
  } else {
    // Feature graphic: keep the text column inside its box.
    const box = text.getBoundingClientRect();
    let guard = 40;
    while ([title, subtitle].some((e) => e.scrollWidth > box.width + 1) && guard--) {
      title.style.fontSize = `${parseFloat(getComputedStyle(title).fontSize) - 2}px`;
    }
    const wm = document.querySelector('.wordmark').getBoundingClientRect();
    if (title.getBoundingClientRect().top < wm.bottom + 16) warn('feature headline crowds the wordmark');
  }
  window.__titleSize = parseFloat(getComputedStyle(title).fontSize);
  if (title.style.fontSize && !forced) warn(`title shrunk to ${title.style.fontSize} to fit`);

  // ---- 4. loupe --------------------------------------------------------
  if (cfg.loupe && img.naturalWidth) {
    const { rect, zoom = 1.6, at } = cfg.loupe;
    const [sx, sy, sw, sh] = rect;
    const k = scale * zoom;                              // screenshot px → loupe px
    const w = sw * k;
    const h = sh * k;
    if (k > 1.25) warn(`loupe upsamples the capture ${k.toFixed(2)}× — it will look soft (use a higher-res capture or a lower zoom)`);

    // Default: centred over the source rectangle as it appears in the frame.
    const phoneBox = screen.getBoundingClientRect();
    const srcCx = phoneBox.left + (sx + sw / 2) * scale;
    const srcCy = phoneBox.top + (sy - offset + sh / 2) * scale;
    let left = at ? at[0] : srcCx - w / 2;
    let top = at ? at[1] : srcCy - h / 2;

    const margin = 40;
    const cw = canvas.clientWidth;
    if (w > cw - 2 * margin) warn(`loupe is ${Math.round(w)}px wide, wider than the canvas allows — lower zoom or shrink rect`);
    left = Math.min(Math.max(left, margin), cw - margin - w);
    top = Math.min(Math.max(top, margin), canvasH - margin - h);
    const textBottom = text.offsetTop + text.offsetHeight;
    if (top < textBottom + 24) warn('loupe overlaps the caption');

    const loupe = document.createElement('div');
    loupe.className = 'loupe';
    Object.assign(loupe.style, {
      left: `${left}px`, top: `${top}px`, width: `${w}px`, height: `${h}px`,
    });
    const li = document.createElement('img');
    li.src = img.src;
    Object.assign(li.style, {
      width: `${img.naturalWidth * k}px`,
      left: `${-sx * k}px`,
      top: `${-sy * k}px`,
    });
    loupe.appendChild(li);
    canvas.appendChild(loupe);
    await li.decode().catch(() => {});
  }

  window.__layoutWarnings = warnings;
  window.__layoutDone = true;
})();
