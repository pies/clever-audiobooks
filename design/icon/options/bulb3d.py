# Version "1. Silver" (tube-shaded headphones and thread) with ways to make the bulb itself feel 3D.
from textures import GLASS, BAND, GROUP, book, glow, rad, lin
from tubes import band, cup, thread, SILVER, GLOSS, BULB

gd, gc = glow(a=0.6, b=0.25)
TH = ('#64748B', '#CBD5E1', '#FFFFFF', '#475569')
DEFS = (gd + BULB + f'<clipPath id="bc"><path d="{GLASS}"/></clipPath>'
        + rad('sph', [(0, '#FFFDE7'), (0.35, '#FDE047'), (0.75, '#F59E0B'), (1, '#B45309')], cx=0.36, cy=0.3, r=0.8)
        + '<filter id="soft" x="-30%" y="-30%" width="160%" height="160%"><feGaussianBlur stdDeviation="1.3"/></filter>'
        + '<filter id="soft2" x="-30%" y="-30%" width="160%" height="160%"><feGaussianBlur stdDeviation="0.6"/></filter>'
        + '<linearGradient id="neck" gradientUnits="userSpaceOnUse" x1="39" y1="0" x2="69" y2="0"><stop offset="0" stop-color="#B45309" stop-opacity="0.55"/>'
          '<stop offset="0.35" stop-color="#FFFFFF" stop-opacity="0.15"/><stop offset="0.7" stop-color="#B45309" stop-opacity="0"/><stop offset="1" stop-color="#92400E" stop-opacity="0.6"/></linearGradient>'
        + '<linearGradient id="fade" gradientUnits="userSpaceOnUse" x1="0" y1="57" x2="0" y2="65"><stop offset="0" stop-color="#000"/><stop offset="1" stop-color="#FFF"/></linearGradient>'
          '<mask id="fadein" maskUnits="userSpaceOnUse" x="0" y="0" width="108" height="108"><rect width="108" height="108" fill="url(#fade)"/></mask>'
        + '<linearGradient id="refl" x1="0" y1="0" x2="1" y2="0"><stop offset="0" stop-color="#FFFFFF" stop-opacity="0"/><stop offset="0.5" stop-color="#FFFFFF" stop-opacity="0.35"/><stop offset="1" stop-color="#FFFFFF" stop-opacity="0"/></linearGradient>')

def bulb_fill(f):
    return f'<path d="{GLASS}" fill="{f}"/>'

EDGE = f'<g clip-path="url(#bc)"><path d="{GLASS}" fill="none" stroke="#B45309" stroke-width="3" opacity="0.45" filter="url(#soft2)"/></g>'
# The glass edge without its bottom, which the base covers.
OPEN_GLASS = GLASS.rstrip(' Z')
RIM = (f'<path d="{OPEN_GLASS}" fill="none" stroke="#FFF8C5" stroke-width="0.9" opacity="0.9"/>'
       '<path d="M72.5 50 C70.5 56 66 60 64.6 65" fill="none" stroke="#FFFBEB" stroke-width="1.6" stroke-linecap="round" opacity="0.85"/>')
# The neck's round shading fades in from above, so it has no hard top edge.
NECK = f'<g clip-path="url(#bc)" mask="url(#fadein)"><rect x="34" y="52" width="40" height="17" fill="url(#neck)"/><rect x="34" y="64.5" width="40" height="4" fill="#92400E" opacity="0.35" filter="url(#soft2)"/></g>'
SHADOWS = (f'<g clip-path="url(#bc)" filter="url(#soft)" opacity="0.45">'
           f'<path d="{BAND}" fill="none" stroke="#7C2D12" stroke-width="4" transform="translate(1.2 2.6)"/>'
           f'<rect x="33" y="37" width="5" height="20" rx="2.5" fill="#7C2D12"/><rect x="72.5" y="38" width="4" height="20" rx="2" fill="#7C2D12"/></g>')
BOOK_TINT = '<rect x="43.5" y="34" width="21" height="26" rx="1.8" fill="#FDE047" opacity="0.18"/>'
REFLECT = f'<g clip-path="url(#bc)"><path d="M41 26 L48 26 L41 62 L35 62 Z" fill="url(#refl)" transform="skewX(-8)"/></g>'

def icon(fill='url(#b3)', under='', over=''):
    # under: effects on the glass behind the book; over: on top of the book (glass, light).
    return (gc + bulb_fill(fill) + under + thread(*TH) + book('#F97316', '#C2410C') + over + GLOSS
            + band('#94A3B8', '#E2E8F0', '#FFFFFF') + cup(23, 35, *SILVER) + cup(72, 35, *SILVER, right=True))

V = [
    ('1. As now', icon()),
    ('2. Sphere shading', icon('url(#sph)', under=EDGE)),
    ('3. Glass rim', icon(under=EDGE, over=RIM)),
    ('4. Book behind glass', icon(over=BOOK_TINT + REFLECT)),
    ('5. Shadows', icon(under=NECK + SHADOWS)),
    ('6. All together', icon('url(#sph)', under=EDGE + NECK + SHADOWS, over=BOOK_TINT + REFLECT + RIM)),
]

cells = []
for n, (name, art) in enumerate(V):
    col, row = n % 3, n // 3
    x, y = 20 + col * 290, 20 + row * 330
    for size, ox, oy in ((200, x, y), (48, x + 214, y + 152)):
        cells.append(f'<svg x="{ox}" y="{oy}" width="{size}" height="{size}" viewBox="18 18 72 72"><defs>{DEFS}<clipPath id="c{n}{size}"><rect x="18" y="18" width="72" height="72" rx="20"/></clipPath></defs>'
                     f'<g clip-path="url(#c{n}{size})"><rect width="108" height="108" fill="#1E293B"/><g transform="{GROUP}">{art}</g></g></svg>')
    cells.append(f'<text x="{x}" y="{y + 232}" font-family="sans-serif" font-size="20" fill="#E5E7EB">{name}</text>')
W, H = 20 + 3 * 290, 20 + 2 * 330
open('bulb3d.svg', 'w').write(f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}"><rect width="{W}" height="{H}" fill="#2B2B2B"/>{"".join(cells)}</svg>')
