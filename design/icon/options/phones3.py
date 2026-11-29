# "Glossy glass" with the headphones shaded properly: the light comes from the upper left, as on
# the bulb's shine, and every version lights the band and both cups the same way.
from textures import GLASS, BAND, GROUP, bulb, base, book, glow, rad

gd, gc = glow(a=0.6, b=0.25)
BULB = rad('b3', [(0, '#FFFDE7'), (0.5, '#FDE047'), (1, '#F59E0B')], cx=0.5, cy=0.45, r=0.65)
GLOSS = '<path d="M39 40 A16 16 0 0 1 52 30" fill="none" stroke="#FFFFFF" stroke-width="3" stroke-linecap="round" opacity="0.75"/><circle cx="38" cy="45" r="1.6" fill="#FFFFFF" opacity="0.7"/>'
HEAD = gc + bulb('url(#b3)') + base('#CBD5E1', '#94A3B8', '#64748B') + book('#F97316', '#C2410C') + GLOSS
CUPS = [(23, 35), (72, 35)]  # x, y of each cup (13 x 22)

def user_lin(gid, stops, x1, y1, x2, y2):
    s = ''.join(f'<stop offset="{o}" stop-color="{c}"/>' for o, c in stops)
    return f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}">{s}</linearGradient>'

def cup_shapes(fill, pad, extra=''):
    return ''.join(f'<rect x="{x}" y="{y}" width="13" height="22" rx="6" fill="{fill}" {extra}/><rect x="{x+3.5 if x < 50 else x+4.5}" y="{y+4}" width="5" height="14" rx="2.5" fill="{pad}"/>' for x, y in CUPS)

V = []
# A. One light for the whole headset, from the upper left, in the canvas's own coordinates.
d = user_lin('hl', [(0, '#FFFFFF'), (0.55, '#E2E8F0'), (1, '#94A3B8')], 24, 18, 86, 60)
V.append(('A. One light, upper left', d, f'<path d="{BAND}" fill="none" stroke="url(#hl)" stroke-width="6" stroke-linecap="round"/>' + cup_shapes('url(#hl)', '#64748B')))

# B. A tube: a darker band, a mid tone, and a highlight along its upper edge.
tube = (f'<path d="{BAND}" fill="none" stroke="#94A3B8" stroke-width="6" stroke-linecap="round"/>'
        f'<path d="{BAND}" fill="none" stroke="#E2E8F0" stroke-width="4" stroke-linecap="round" transform="translate(-0.3 -0.6)"/>'
        f'<path d="M30 40 A25.33 25.33 0 0 1 60 21.4" fill="none" stroke="#FFFFFF" stroke-width="1.4" stroke-linecap="round" transform="translate(-0.4 -1.2)" opacity="0.9"/>')
V.append(('B. Tube band', '', tube + cup_shapes('#E2E8F0', '#64748B')))

# C. Cylinder cups: a lit rim on the left, a shaded right side, a dark cushion.
d = user_lin('cyl', [(0, '#FFFFFF'), (0.35, '#E2E8F0'), (1, '#94A3B8')], 0, 0, 1, 0).replace('gradientUnits="userSpaceOnUse" x1="0" y1="0" x2="1" y2="0"', 'x1="0" y1="0" x2="1" y2="0"')
cyl = ''.join(f'<rect x="{x}" y="{y}" width="13" height="22" rx="6" fill="url(#cyl)"/><rect x="{x+1.2}" y="{y+3}" width="1.4" height="16" rx="0.7" fill="#FFFFFF" opacity="0.9"/>'
              f'<rect x="{x+3.5 if x < 50 else x+4.5}" y="{y+4}" width="5" height="14" rx="2.5" fill="#475569"/>' for x, y in CUPS)
V.append(('C. Cylinder cups', d + user_lin('hl', [(0, '#FFFFFF'), (1, '#CBD5E1')], 30, 20, 80, 46),
          f'<path d="{BAND}" fill="none" stroke="url(#hl)" stroke-width="6" stroke-linecap="round"/>' + cyl))

# D. Matte, with a soft shadow where they meet the bulb.
d = '<filter id="sd" x="-20%" y="-20%" width="140%" height="140%"><feDropShadow dx="0.6" dy="1" stdDeviation="0.9" flood-color="#000" flood-opacity="0.4"/></filter>'
V.append(('D. Matte with shadow', d, f'<g filter="url(#sd)"><path d="{BAND}" fill="none" stroke="#E2E8F0" stroke-width="6" stroke-linecap="round"/>{cup_shapes("#E2E8F0", "#64748B")}</g>'))

# E. Glossy plastic: highlights placed like the bulb's.
d = user_lin('hl', [(0, '#FFFFFF'), (1, '#CBD5E1')], 30, 20, 80, 50)
shine = (f'<path d="M33 37 A22 22 0 0 1 47 23.5" fill="none" stroke="#FFFFFF" stroke-width="1.6" stroke-linecap="round" opacity="0.95"/>'
         + ''.join(f'<path d="M{x+2.6} {y+5} V{y+11}" stroke="#FFFFFF" stroke-width="1.6" stroke-linecap="round"/><circle cx="{x+2.6}" cy="{y+14}" r="0.8" fill="#FFFFFF"/>' for x, y in CUPS))
V.append(('E. Glossy plastic', d, f'<path d="{BAND}" fill="none" stroke="url(#hl)" stroke-width="6" stroke-linecap="round"/>' + cup_shapes('url(#hl)', '#64748B') + shine))

# F. Graphite: dark, glossy, against the bright bulb.
d = user_lin('gr', [(0, '#64748B'), (0.5, '#334155'), (1, '#0F172A')], 24, 18, 86, 60)
shineF = (f'<path d="M33 37 A22 22 0 0 1 47 23.5" fill="none" stroke="#CBD5E1" stroke-width="1.4" stroke-linecap="round" opacity="0.8"/>'
          + ''.join(f'<path d="M{x+2.6} {y+5} V{y+11}" stroke="#CBD5E1" stroke-width="1.4" stroke-linecap="round" opacity="0.8"/>' for x, y in CUPS))
V.append(('F. Graphite', d, f'<path d="{BAND}" fill="none" stroke="url(#gr)" stroke-width="6" stroke-linecap="round"/>' + cup_shapes('url(#gr)', '#020617') + shineF))

cells = []
for k, (name, defs, ph) in enumerate(V):
    col, row = k % 3, k // 3
    x, y = 20 + col * 290, 20 + row * 330
    for size, ox, oy in ((200, x, y), (48, x + 214, y + 152)):
        cells.append(f'<svg x="{ox}" y="{oy}" width="{size}" height="{size}" viewBox="18 18 72 72"><defs>{gd}{BULB}{defs}<clipPath id="c{k}{size}"><rect x="18" y="18" width="72" height="72" rx="20"/></clipPath></defs>'
                     f'<g clip-path="url(#c{k}{size})"><rect width="108" height="108" fill="#1E293B"/><g transform="{GROUP}">{HEAD}{ph}</g></g></svg>')
    cells.append(f'<text x="{x}" y="{y + 232}" font-family="sans-serif" font-size="20" fill="#E5E7EB">{name}</text>')
W, H = 20 + 3 * 290, 20 + 2 * 330
open('phones3.svg', 'w').write(f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}"><rect width="{W}" height="{H}" fill="#2B2B2B"/>{"".join(cells)}</svg>')
