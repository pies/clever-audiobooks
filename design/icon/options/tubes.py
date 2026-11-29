# "Glossy glass" with tube shading on the headphone band, the cups and the bulb's thread: a darker
# edge, a lighter core shifted towards the light (upper left), and a thin highlight.
from textures import BAND, GROUP, bulb, book, glow, rad

gd, gc = glow(a=0.6, b=0.25)
BULB = rad('b3', [(0, '#FFFDE7'), (0.5, '#FDE047'), (1, '#F59E0B')], cx=0.5, cy=0.45, r=0.65)
GLOSS = '<path d="M39 40 A16 16 0 0 1 52 30" fill="none" stroke="#FFFFFF" stroke-width="3" stroke-linecap="round" opacity="0.75"/><circle cx="38" cy="45" r="1.6" fill="#FFFFFF" opacity="0.7"/>'

def band(dark, mid, hi, k=1.0):
    return (f'<path d="{BAND}" fill="none" stroke="{dark}" stroke-width="6" stroke-linecap="round"/>'
            f'<path d="{BAND}" fill="none" stroke="{mid}" stroke-width="4" stroke-linecap="round" transform="translate(-0.3 -0.6)"/>'
            f'<path d="M30 40 A25.33 25.33 0 0 1 60 21.4" fill="none" stroke="{hi}" stroke-width="{1.4*k}" stroke-linecap="round" transform="translate(-0.4 -1.2)" opacity="0.9"/>')

def cup(x, y, dark, mid, hi, pad, k=1.0, right=False):
    px = x + (4.5 if right else 3.5)
    return (f'<rect x="{x}" y="{y}" width="13" height="22" rx="6" fill="{dark}"/>'
            f'<rect x="{x+0.7}" y="{y+0.5}" width="11" height="20" rx="5.3" fill="{mid}"/>'
            # the highlight follows the upper-left curve of the cup
            f'<path d="M{x+1.9} {y+12} V{y+6} Q{x+1.9} {y+2} {x+6} {y+1.6}" fill="none" stroke="{hi}" stroke-width="{1.2*k}" stroke-linecap="round" opacity="0.9"/>'
            f'<rect x="{px}" y="{y+4}" width="5" height="14" rx="2.5" fill="{pad}"/>'
            f'<rect x="{px+0.8}" y="{y+5}" width="1.2" height="9" rx="0.6" fill="{hi}" opacity="0.25"/>')

def ring(x, y, w, h, dark, mid, hi, k=1.0):
    return (f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{h/2}" fill="{dark}"/>'
            f'<rect x="{x+0.6}" y="{y+0.3}" width="{w-1.4}" height="{h-1.2}" rx="{(h-1.2)/2}" fill="{mid}"/>'
            f'<path d="M{x+2} {y+1.1} H{x+w*0.55}" stroke="{hi}" stroke-width="{0.9*k}" stroke-linecap="round" opacity="0.9"/>')

def thread(dark, mid, hi, tip, k=1.0):
    return (ring(44, 68, 20, 5, dark, mid, hi, k) + ring(45, 73, 18, 4.5, dark, mid, hi, k)
            + f'<path d="M48 77.5 H60 L57 81.5 H51 Z" fill="{tip}"/>')

def icon(ph, th, k=1.0):
    d, m, h, pad = ph
    return (gc + bulb('url(#b3)') + thread(*th, k=k) + book('#F97316', '#C2410C') + GLOSS
            + band(d, m, h, k) + cup(23, 35, d, m, h, pad, k) + cup(72, 35, d, m, h, pad, k, right=True))

SILVER = ('#94A3B8', '#E2E8F0', '#FFFFFF', '#475569')
V = [
    ('1. Silver', icon(SILVER, ('#64748B', '#CBD5E1', '#FFFFFF', '#475569'))),
    ('2. Bright silver', icon(('#64748B', '#F1F5F9', '#FFFFFF', '#334155'), ('#475569', '#E2E8F0', '#FFFFFF', '#334155'), k=1.2)),
    ('3. Gold', icon(('#B45309', '#FCD34D', '#FFFBEB', '#78350F'), ('#92400E', '#FBBF24', '#FFFBEB', '#78350F'))),
    ('4. Graphite, silver thread', icon(('#0F172A', '#475569', '#CBD5E1', '#020617'), ('#64748B', '#CBD5E1', '#FFFFFF', '#475569'))),
    ('5. Silver, copper thread', icon(SILVER, ('#9A3412', '#FDBA74', '#FFF7ED', '#7C2D12'))),
    ('6. Subtle', icon(('#CBD5E1', '#E2E8F0', '#FFFFFF', '#64748B'), ('#94A3B8', '#CBD5E1', '#F8FAFC', '#64748B'), k=0.8)),
]

cells = []
for n, (name, art) in enumerate(V):
    col, row = n % 3, n // 3
    x, y = 20 + col * 290, 20 + row * 330
    for size, ox, oy in ((200, x, y), (48, x + 214, y + 152)):
        cells.append(f'<svg x="{ox}" y="{oy}" width="{size}" height="{size}" viewBox="18 18 72 72"><defs>{gd}{BULB}<clipPath id="c{n}{size}"><rect x="18" y="18" width="72" height="72" rx="20"/></clipPath></defs>'
                     f'<g clip-path="url(#c{n}{size})"><rect width="108" height="108" fill="#1E293B"/><g transform="{GROUP}">{art}</g></g></svg>')
    cells.append(f'<text x="{x}" y="{y + 232}" font-family="sans-serif" font-size="20" fill="#E5E7EB">{name}</text>')
W, H = 20 + 3 * 290, 20 + 2 * 330
open('tubes.svg', 'w').write(f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}"><rect width="{W}" height="{H}" fill="#2B2B2B"/>{"".join(cells)}</svg>')
