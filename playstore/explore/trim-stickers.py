# Crops each sticker still in assets/stickers to its artwork (alpha bounds) plus a 3% margin,
# centred on a transparent square. Run after `DSF=2 NOTRIM=1 node render-reactions.mjs assets/stickers`.
import glob, os
from PIL import Image

here = os.path.dirname(os.path.abspath(__file__))
for f in sorted(glob.glob(os.path.join(here, 'assets', 'stickers', '*.png'))):
    im = Image.open(f).convert('RGBA')
    box = im.getchannel('A').point(lambda a: 255 if a > 8 else 0).getbbox()
    art = im.crop(box)
    side = int(max(art.size) * 1.06)
    out = Image.new('RGBA', (side, side), (0, 0, 0, 0))
    out.alpha_composite(art, ((side - art.width) // 2, (side - art.height) // 2))
    out.save(f)
    print(os.path.basename(f), im.size, box, '->', out.size)
