// Hortay UI kit for the store art: the app's icons and component builders (post card, chips,
// media). Shared by a-fan-set.html and video.html; both set the global data object D first.
// The app's vector drawables (res/drawable/sym_*.xml), path data copied verbatim.
const P = {
  line_comment: ['24', 'M7.8,19.6A8.6,8.6 0,1 0,4.4 16.2L3.2,20.8Z', true],
  line_forward: ['24', 'M14.5,5L20.5,11L14.5,17M20.5,11H10.5A6.5,6.5 0,0 0,4 17.5V19.5', true],
  line_views: ['24', 'M2.5,12C4.6,7.6 8,5.25 12,5.25C16,5.25 19.4,7.6 21.5,12C19.4,16.4 16,18.75 12,18.75C8,18.75 4.6,16.4 2.5,12ZM15,12A3,3 0,1 1,9 12A3,3 0,1 1,15 12Z', true],
  more_horiz: ['960', 'M184,480a56,56 0,1 0,112 0a56,56 0,1 0,-112 0ZM424,480a56,56 0,1 0,112 0a56,56 0,1 0,-112 0ZM664,480a56,56 0,1 0,112 0a56,56 0,1 0,-112 0Z'],
  dynamic_feed: ['960', 'M156.41,854.59Q118.63,854.59 92.02,827.98Q65.41,801.37 65.41,763.59L65.41,529.09Q65.41,509.93 78.59,496.76Q91.76,483.59 110.91,483.59Q130.07,483.59 143.24,496.76Q156.41,509.93 156.41,529.09L156.41,763.59L470.91,763.59Q490.07,763.59 503.24,776.76Q516.41,789.93 516.41,809.09Q516.41,828.24 503.24,841.41Q490.07,854.59 470.91,854.59L156.41,854.59ZM323.59,687.41Q285.8,687.41 259.2,660.8Q232.59,634.2 232.59,596.41L232.59,361.91Q232.59,342.76 245.76,329.59Q258.93,316.41 278.09,316.41Q297.24,316.41 310.41,329.59Q323.59,342.76 323.59,361.91L323.59,596.41L638.09,596.41Q657.24,596.41 670.41,609.59Q683.59,622.76 683.59,641.91Q683.59,661.07 670.41,674.24Q657.24,687.41 638.09,687.41L323.59,687.41ZM491,520Q453.22,520 426.61,493.39Q400,466.78 400,429L400,196.41Q400,158.63 426.61,132.02Q453.22,105.41 491,105.41L803.59,105.41Q841.37,105.41 867.98,132.02Q894.59,158.63 894.59,196.41L894.59,429Q894.59,466.78 867.98,493.39Q841.37,520 803.59,520L491,520ZM491,429L803.59,429L803.59,276.41L491,276.41L491,429Z'],
  search: ['960', 'M378.09,645.5Q266.93,645.5 189.76,568.33Q112.59,491.15 112.59,380Q112.59,268.85 189.76,191.67Q266.93,114.5 378.09,114.5Q489.24,114.5 566.41,191.67Q643.59,268.85 643.59,380Q643.59,424.48 630.07,463.12Q616.54,501.76 593.5,531.28L815.59,753.61Q828.26,766.52 828.26,785.55Q828.26,804.59 815.35,817.26Q802.67,829.93 783.52,829.93Q764.37,829.93 751.7,817.26L529.85,595.41Q500.09,618.46 461.21,631.98Q422.33,645.5 378.09,645.5ZM378.09,554.5Q450.93,554.5 501.76,503.67Q552.59,452.85 552.59,380Q552.59,307.15 501.76,256.33Q450.93,205.5 378.09,205.5Q305.24,205.5 254.41,256.33Q203.59,307.15 203.59,380Q203.59,452.85 254.41,503.67Q305.24,554.5 378.09,554.5Z'],
  check_circle: ['24', 'm10.6 13.8l-2.15-2.15q-.275-.275-.7-.275t-.7.275t-.275.7t.275.7L9.9 15.9q.3.3.7.3t.7-.3l5.65-5.65q.275-.275.275-.7t-.275-.7t-.7-.275t-.7.275zM12 22q-2.075 0-3.9-.788t-3.175-2.137T2.788 15.9T2 12t.788-3.9t2.137-3.175T8.1 2.788T12 2t3.9.788t3.175 2.137T21.213 8.1T22 12t-.788 3.9t-2.137 3.175t-3.175 2.138T12 22m0-2q3.35 0 5.675-2.325T20 12t-2.325-5.675T12 4T6.325 6.325T4 12t2.325 5.675T12 20m0-8'],
  format_quote: ['960', 'M253.15,661.67L310.2,563.59Q243.48,561.67 197.32,513.84Q151.15,466 151.15,400Q151.15,331.85 199.35,283.77Q247.54,235.7 315.7,235.7Q383.85,235.7 431.92,283.77Q480,331.85 480,400Q480,423.09 474.62,442.66Q469.24,462.24 458.72,480L328.61,705.5Q322.89,715.46 313.06,721.43Q303.24,727.41 291.22,727.41Q266.11,727.41 253.41,705.5Q240.72,683.59 253.15,661.67ZM621.76,661.91L678.8,563.59Q612.09,561.67 566.04,513.84Q520,466 520,400Q520,331.85 568.08,283.77Q616.15,235.7 684.3,235.7Q752.46,235.7 800.65,283.77Q848.85,331.85 848.85,400Q848.85,423.09 843.47,442.66Q838.09,462.24 827.57,480L697.22,705.5Q691.5,715.46 681.67,721.43Q671.84,727.41 659.83,727.41Q634.72,727.41 622.14,705.62Q609.57,683.83 621.76,661.91Z'],
  chevron_right: ['960', 'M496.35,480L344.17,327.83Q331.5,315.15 331.5,296Q331.5,276.85 344.17,264.17Q356.85,251.5 376,251.5Q395.15,251.5 407.83,264.17L591.59,447.93Q598.3,454.65 601.4,462.85Q604.5,471.04 604.5,480Q604.5,488.96 601.4,497.15Q598.3,505.35 591.59,512.07L407.83,695.83Q395.15,708.5 376,708.5Q356.85,708.5 344.17,695.83Q331.5,683.15 331.5,664Q331.5,644.85 344.17,632.17L496.35,480Z'],
  add: ['960', 'M434.5,525.5L237.37,525.5Q218.22,525.5 205.04,512.33Q191.87,499.15 191.87,480Q191.87,460.85 205.04,447.67Q218.22,434.5 237.37,434.5L434.5,434.5L434.5,237.37Q434.5,218.22 447.67,205.04Q460.85,191.87 480,191.87Q499.15,191.87 512.33,205.04Q525.5,218.22 525.5,237.37L525.5,434.5L722.63,434.5Q741.78,434.5 754.96,447.67Q768.13,460.85 768.13,480Q768.13,499.15 754.96,512.33Q741.78,525.5 722.63,525.5L525.5,525.5L525.5,722.63Q525.5,741.78 512.33,754.96Q499.15,768.13 480,768.13Q460.85,768.13 447.67,754.96Q434.5,741.78 434.5,722.63L434.5,525.5Z'],
  arrow_back: ['960', 'M326.15,525.5L512.83,712.17Q526.5,725.85 526.12,744.24Q525.74,762.63 512.07,776.3Q498.39,788.98 480,789.36Q461.61,789.74 447.93,776.07L183.93,512.07Q177.22,505.35 174.12,497.15Q171.02,488.96 171.02,480Q171.02,471.04 174.12,462.85Q177.22,454.65 183.93,447.93L448.17,183.7Q461.09,170.78 479.74,170.78Q498.39,170.78 512.07,183.7Q525.74,197.37 525.74,216.14Q525.74,234.91 512.07,248.59L326.15,434.5L762.63,434.5Q781.78,434.5 794.96,447.67Q808.13,460.85 808.13,480Q808.13,499.15 794.96,512.33Q781.78,525.5 762.63,525.5L326.15,525.5Z'],
};
const icon = (name, cls = 'u20') => { const [vb, d, line] = P[name]; return `<svg class="i ${line ? 'line ' : ''}${cls}" viewBox="0 0 ${vb} ${vb}"><path d="${d}"/></svg>`; };

let D;
const fill = (s, ...a) => a.reduce((r, v) => r.replace(/%[sd]/, v), s);
const esc = (s) => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
const rich = (s) => esc(s).replace(/&lt;(\/?)b&gt;/g, '<$1b>').replace(/\n/g, '<br>');
const title = (k) => D.channels[k].title;
function ago(min) { return min < 60 ? fill(D.ui.min, min) : fill(D.ui.hour, Math.round(min / 60)); }
function fmt(n) { return n >= 1000 ? (Math.round(n / 100) / 10).toString().replace(/\.0$/, '') + 'K' : String(n); }
const AVC = ['#7C6FD8', '#E0795A', '#3E9F86', '#C8A23A', '#5B8BD8'];
function av(key) {
  const url = D.avatars[key];
  const name = (D.channels[key] && D.channels[key].title) || D.commenters[key] || '?';
  return url ? `<div class="av" style="background-image:url('${url}')"></div>`
    : `<div class="av" style="background:${AVC[[...key].reduce((a, c) => a + c.charCodeAt(0), 0) % AVC.length]}">${esc(name[0])}</div>`;
}
// Reaction glyph: Telegram's own artwork (assets/reactions/<cp>.png) when we have it.
function glyph(e) {
  const cp = [...e.replace(/️/g, '')].map((c) => c.codePointAt(0).toString(16)).join('-');
  return D.reactionArt[cp] ? `<span class="g" style="background-image:url('${D.reactionArt[cp]}')"></span>` : `<span class="g">${e}</span>`;
}
function chip(e, count, o = {}) {
  const tail = o.faces ? `<span class="fp">${o.faces.map((k) => av(k)).join('')}</span>` : fmt(count);
  return `<span class="chip${o.on ? ' on' : ''}">${glyph(e)}${tail}</span>`;
}
function mediaBlock(p, o = {}) {
  const m = p.media && p.media[0]; if (!m) return '';
  const f = m.file.split('/').pop(); const url = D.posts[f];
  const stand = f.includes('cardamom') ? 'ph-bread' : 'ph-embank';
  const ar = (m.aspect || '4:3').replace(':', '/');
  const crop = o.mediaAspect ? `aspect-ratio:${o.mediaAspect}` : `aspect-ratio:${ar}`;
  if (m.spoiler) return `<div class="media spoiler" style="${crop}"><div class="pic ${url ? '' : stand}" ${url ? `style="background-image:url('${url}')"` : ''}></div></div>`;
  return `<div class="media ${url ? '' : stand}" style="${crop};${url ? `background-image:url('${url}')` : ''}"></div>`;
}

/** PostCard: coverage line, header, media/caption in the post's order, series fold, action row. */
function post(p, o = {}) {
  const d = p.display || {};
  const text = `<div class="txt">${rich(D.text[p.id] || p.text)}</div>`;
  const media = mediaBlock(p, o);
  const body = o.captionAbove ? text + media : media + text;
  const cov = o.covered ? `<div class="cov">${icon('dynamic_feed', 'u16')}<span class="faces">${o.covered.map((k) => av(k)).join('')}</span><span class="t">${esc(fill(D.ui.coveredBy, fill(D.ui.and, '\u0001', '\u0002'))).replace('\u0001', `<span class="nw">${esc(title(o.covered[0]))}</span>`).replace('\u0002', `<span class="nw">${esc(title(o.covered[1]))}</span>`)}</span></div>` : '';
  const series = o.series ? `<div class="series"><span class="ic">${icon('dynamic_feed', 'u18')}</span><div class="tx"><div class="t1">${esc(fill(D.ui.seriesMore, o.series.count))}</div><div class="t2">${esc(o.series.latest)}</div></div><span class="chev">${icon('chevron_right', 'u18')}</span></div>` : '';
  const reactions = Object.entries(d.reactions || {}).slice(0, o.chips || 2);
  const acts = `<div class="acts">
    ${d.comments ? `<span class="act">${icon('line_comment')}${d.comments}</span>` : ''}
    <span class="act">${icon('line_forward')}</span>
    <span class="chips">${reactions.map(([e, c], i) => chip(e, c, { on: o.reacted && i === 0 })).join('')}</span>
    <span class="act views">${icon('line_views')}${fmt(d.views || 0)}</span></div>`;
  return `<article class="post${o.last ? ' last' : ''}">${cov}
    <header class="hdr">${av(p.channel)}<div class="nm"><b>${esc(title(p.channel))}</b><span>${ago(p.minutes_ago)}</span></div><span class="more">${icon('more_horiz')}</span></header>
    ${o.noBody ? '' : body}${series}${o.noActs ? '' : acts}</article>`;
}
