# The chosen icon: the halo of "Purple, halo" in the colours of "Navy, orange book"; book higher and
# larger; scaled to fill the icon. Writes the art (108x108 canvas) and a preview in launcher masks.
from glow import halo

def phones(col, pad, gap=2.33, w=6):
    # The band follows the bulb at an even distance: centred on the bulb's centre (54, 46), radius
    # 20 + gap + half the band. The cups overlap the bulb's widest point (x 34 and 74) a little.
    r = 20 + gap + w / 2
    return (f'<path d="M{54-r} 46 A{r} {r} 0 0 1 {54+r} 46" fill="none" stroke="{col}" stroke-width="{w}" stroke-linecap="round"/>'
            f'<rect x="23" y="35" width="13" height="22" rx="6" fill="{col}"/><rect x="26.5" y="39" width="5" height="14" rx="2.5" fill="{pad}"/>'
            f'<rect x="72" y="35" width="13" height="22" rx="6" fill="{col}"/><rect x="76.5" y="39" width="5" height="14" rx="2.5" fill="{pad}"/>')
from bulbs import glass, base, closed_book

BG = '#1E293B'
GLOW = ('<radialGradient id="glow" cx="0.5" cy="0.5" r="0.5">'
        '<stop offset="0" stop-color="#FDE047" stop-opacity="0.55"/><stop offset="0.55" stop-color="#FDE047" stop-opacity="0.22"/>'
        '<stop offset="1" stop-color="#FDE047" stop-opacity="0"/></radialGradient>')
# A soft glow fading out, instead of rings (rings of yellow on navy turn olive).
art = ('<circle cx="54" cy="46" r="40" fill="url(#glow)"/>' + glass('#FDE047') + base('#94A3B8', '#64748B')
       + closed_book(w=21, h=26, cy=47, cover='#F97316', spine='#C2410C') + phones('#E2E8F0', '#94A3B8'))
# Content spans y 10..81 around (54, 46): scale it up into the visible middle 72.
group = f'<g transform="translate(54 55) scale(0.87) translate(-54 -48)">{art}</g>'
open('final_art.svg', 'w').write(f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108"><defs>{GLOW}</defs><rect width="108" height="108" fill="{BG}"/>{group}</svg>')

def masked(size, shape, x, y):
    m = '<circle cx="54" cy="54" r="36"/>' if shape == 'c' else '<rect x="18" y="18" width="72" height="72" rx="20"/>'
    return (f'<svg x="{x}" y="{y}" width="{size}" height="{size}" viewBox="18 18 72 72"><defs>{GLOW}<clipPath id="m{shape}{size}">{m}</clipPath></defs>'
            f'<g clip-path="url(#m{shape}{size})"><rect width="108" height="108" fill="{BG}"/>{group}</g></svg>')
parts = [masked(240, 'c', 20, 20), masked(240, 's', 280, 20), masked(96, 'c', 540, 20), masked(48, 'c', 660, 20), masked(96, 's', 540, 140), masked(48, 's', 660, 140)]
open('final_prev.svg', 'w').write(f'<svg xmlns="http://www.w3.org/2000/svg" width="740" height="280"><rect width="740" height="280" fill="#2b2b2b"/>{"".join(parts)}</svg>')
