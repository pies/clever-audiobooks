# Ten finishes for the chosen shape (lightbulb head, book inside, headphones on): same geometry,
# different surfaces. 108x108 adaptive-icon canvases.
GLASS = 'M44 68 C44 61 34 57 34 46 A20 20 0 1 1 74 46 C74 57 64 61 64 68 Z'
BAND = 'M28.67 46 A25.33 25.33 0 0 1 79.33 46'
BOOK = dict(x=43.5, y=34, w=21, h=26)
GROUP = 'translate(54 55) scale(0.87) translate(-54 -48)'

def bulb(fill, extra=''):
    return f'<path d="{GLASS}" fill="{fill}" {extra}/>'

def base(c1, c2, c3=None):
    c3 = c3 or c2
    return (f'<rect x="44" y="68" width="20" height="5" rx="2" fill="{c1}"/>'
            f'<rect x="45" y="73" width="18" height="4" rx="2" fill="{c2}"/>'
            f'<path d="M48 77 H60 L57 81 H51 Z" fill="{c3}"/>')

def book(cover, spine, pages='#F8FAFC', label='#FFFFFF', label_op=0.8, extra=''):
    b = BOOK
    return (f'<rect x="{b["x"]}" y="{b["y"]}" width="{b["w"]}" height="{b["h"]}" rx="1.8" fill="{cover}" {extra}/>'
            f'<rect x="{b["x"]}" y="{b["y"]}" width="3.5" height="{b["h"]}" rx="1" fill="{spine}"/>'
            f'<rect x="{b["x"]+b["w"]-2.5}" y="{b["y"]+1.5}" width="2.5" height="{b["h"]-3}" fill="{pages}"/>'
            f'<rect x="{b["x"]+6}" y="{b["y"]+4}" width="{b["w"]-10}" height="2" rx="1" fill="{label}" opacity="{label_op}"/>')

def phones(band, cup, pad, w=6, band_extra='', cup_extra=''):
    return (f'<path d="{BAND}" fill="none" stroke="{band}" stroke-width="{w}" stroke-linecap="round" {band_extra}/>'
            f'<rect x="23" y="35" width="13" height="22" rx="6" fill="{cup}" {cup_extra}/><rect x="26.5" y="39" width="5" height="14" rx="2.5" fill="{pad}"/>'
            f'<rect x="72" y="35" width="13" height="22" rx="6" fill="{cup}" {cup_extra}/><rect x="76.5" y="39" width="5" height="14" rx="2.5" fill="{pad}"/>')

def glow(col='#FDE047', a=0.55, b=0.22, r=40, gid='glow'):
    d = (f'<radialGradient id="{gid}" cx="0.5" cy="0.5" r="0.5"><stop offset="0" stop-color="{col}" stop-opacity="{a}"/>'
         f'<stop offset="0.55" stop-color="{col}" stop-opacity="{b}"/><stop offset="1" stop-color="{col}" stop-opacity="0"/></radialGradient>')
    return d, f'<circle cx="54" cy="46" r="{r}" fill="url(#{gid})"/>'

def lin(gid, stops, x2=0, y2=1):
    s = ''.join(f'<stop offset="{o}" stop-color="{c}"/>' for o, c in stops)
    return f'<linearGradient id="{gid}" x1="0" y1="0" x2="{x2}" y2="{y2}">{s}</linearGradient>'

def rad(gid, stops, cx=0.4, cy=0.35, r=0.7):
    s = ''.join(f'<stop offset="{o}" stop-color="{c}"/>' for o, c in stops)
    return f'<radialGradient id="{gid}" cx="{cx}" cy="{cy}" r="{r}">{s}</radialGradient>'

NOISE = lambda fid, freq=0.9, op=0.25, scale=1: (
    f'<filter id="{fid}" x="-15%" y="-15%" width="130%" height="130%"><feTurbulence type="fractalNoise" baseFrequency="{freq}" numOctaves="2" seed="3"/>'
    f'<feColorMatrix type="saturate" values="0"/><feComponentTransfer><feFuncA type="linear" slope="{op}"/></feComponentTransfer>'
    f'<feComposite in2="SourceGraphic" operator="in"/><feBlend in="SourceGraphic" mode="multiply"/></filter>')

V = []
# 1. Flat (the chosen one)
gd, gc = glow()
V.append(('Flat', '#1E293B', gd, gc + bulb('#FDE047') + base('#94A3B8', '#64748B') + book('#F97316', '#C2410C') + phones('#E2E8F0', '#E2E8F0', '#94A3B8')))

# 2. Soft gradients
gd, gc = glow()
d = gd + rad('b2', [(0, '#FFF7AE'), (0.6, '#FDE047'), (1, '#EAB308')]) + lin('k2', [(0, '#FB923C'), (1, '#EA580C')], 1, 1) \
    + lin('h2', [(0, '#F8FAFC'), (1, '#CBD5E1')]) + lin('m2', [(0, '#CBD5E1'), (0.5, '#94A3B8'), (1, '#64748B')])
V.append(('Soft gradients', 'url(#bg2)', d + lin('bg2', [(0, '#334155'), (1, '#0F172A')]),
          gc + bulb('url(#b2)') + base('url(#m2)', '#64748B', '#475569') + book('url(#k2)', '#C2410C') + phones('url(#h2)', 'url(#h2)', '#94A3B8')))

# 3. Glossy glass: a highlight on the bulb, a warm filament glow behind the book
gd, gc = glow(a=0.6, b=0.25)
d = gd + rad('b3', [(0, '#FFFDE7'), (0.5, '#FDE047'), (1, '#F59E0B')], cx=0.5, cy=0.45, r=0.65) + lin('h3', [(0, '#FFFFFF'), (1, '#94A3B8')])
gloss = '<path d="M39 40 A16 16 0 0 1 52 30" fill="none" stroke="#FFFFFF" stroke-width="3" stroke-linecap="round" opacity="0.75"/><circle cx="38" cy="45" r="1.6" fill="#FFFFFF" opacity="0.7"/>'
V.append(('Glossy glass', '#1E293B', d, gc + bulb('url(#b3)') + base('#CBD5E1', '#94A3B8', '#64748B') + book('#F97316', '#C2410C') + gloss
          + phones('url(#h3)', 'url(#h3)', '#64748B')))

# 4. Brushed metal: gold headphones, a threaded steel base
gd, gc = glow()
d = gd + lin('au', [(0, '#FEF3C7'), (0.25, '#F59E0B'), (0.5, '#FDE68A'), (0.75, '#B45309'), (1, '#FCD34D')], 1, 0.3) \
    + lin('st', [(0, '#E2E8F0'), (0.3, '#94A3B8'), (0.5, '#F1F5F9'), (0.7, '#64748B'), (1, '#CBD5E1')], 1, 0)
thread = '<path d="M44.5 70 H63.5 M44.5 72 H63.5 M45.5 75 H62.5" stroke="#475569" stroke-width="0.6" opacity="0.6"/>'
V.append(('Brushed metal', '#0F172A', d, gc + bulb('#FDE047') + base('url(#st)', 'url(#st)', '#475569') + thread + book('#EA580C', '#9A3412')
          + phones('url(#au)', 'url(#au)', '#78350F')))

# 5. Leather and gold: a leather-bound book with gold lettering, fabric pads
gd, gc = glow()
d = gd + NOISE('lea', 1.6, 0.55) + NOISE('fab', 2.5, 0.4) + lin('gold', [(0, '#FDE68A'), (1, '#B45309')], 1, 1)
lettering = '<rect x="50" y="38" width="11" height="1.6" rx="0.8" fill="url(#gold)"/><rect x="51.5" y="41" width="8" height="1.2" rx="0.6" fill="url(#gold)"/><path d="M47 34 V60" stroke="url(#gold)" stroke-width="0.8"/>'
V.append(('Leather and gold', '#1C1917', d, gc + bulb('#FDE047') + base('#A8A29E', '#78716C')
          + book('#9A3412', '#7C2D12', pages='#FEF3C7', label_op=0, extra='filter="url(#lea)"') + lettering
          + phones('#D6D3D1', '#D6D3D1', '#57534E', cup_extra='filter="url(#fab)"')))

# 6. Paper cut: layers with soft shadows on a paper-grain background
d = '<filter id="sh" x="-20%" y="-20%" width="140%" height="140%"><feDropShadow dx="0.8" dy="1.4" stdDeviation="1" flood-color="#000" flood-opacity="0.35"/></filter>' + NOISE('pap', 1.2, 0.18)
layers = (f'<g filter="url(#sh)"><circle cx="54" cy="46" r="36" fill="#334155"/></g><g filter="url(#sh)"><circle cx="54" cy="46" r="30" fill="#475569"/></g>'
          f'<g filter="url(#sh)">{bulb("#FDE047")}</g><g filter="url(#sh)">{base("#94A3B8", "#64748B")}</g><g filter="url(#sh)">{book("#F97316", "#C2410C")}</g>'
          f'<g filter="url(#sh)">{phones("#E2E8F0", "#E2E8F0", "#94A3B8")}</g>')
V.append(('Paper cut', '#1E293B', d, f'<g filter="url(#pap)">{layers}</g>'))

# 7. Risograph: flat inks, slightly off register, with grain
d = NOISE('grain', 1.8, 0.5)
riso = (f'<g opacity="0.85" transform="translate(1.2 0.8)">{bulb("#F97316")}</g>' + bulb('#FDE047', 'opacity="0.92"') + base('#64748B', '#475569')
        + book('#E11D48', '#9F1239', label='#FDE047') + phones('#F1F5F9', '#F1F5F9', '#E11D48'))
V.append(('Risograph', '#1E3A5F', d, f'<g filter="url(#grain)">{riso}</g>'))

# 8. Neon: glowing tubes on black
d = '<filter id="neon" x="-30%" y="-30%" width="160%" height="160%"><feGaussianBlur stdDeviation="1.6" result="b"/><feMerge><feMergeNode in="b"/><feMergeNode in="b"/><feMergeNode in="SourceGraphic"/></feMerge></filter>'
neon = (f'<g filter="url(#neon)" fill="none" stroke-linecap="round" stroke-linejoin="round">'
        f'<path d="{GLASS}" stroke="#FDE047" stroke-width="2.2"/>'
        f'<path d="M46 72 H62 M47 76 H61" stroke="#FDE047" stroke-width="2"/>'
        f'<rect x="{BOOK["x"]+1}" y="{BOOK["y"]+1}" width="{BOOK["w"]-2}" height="{BOOK["h"]-2}" rx="2" stroke="#FB923C" stroke-width="2"/>'
        f'<path d="M{BOOK["x"]+5} {BOOK["y"]+1} V{BOOK["y"]+BOOK["h"]-1}" stroke="#FB923C" stroke-width="1.6"/>'
        f'<path d="{BAND}" stroke="#22D3EE" stroke-width="2.4"/>'
        f'<rect x="24" y="36" width="11" height="20" rx="5" stroke="#22D3EE" stroke-width="2.2"/><rect x="73" y="36" width="11" height="20" rx="5" stroke="#22D3EE" stroke-width="2.2"/></g>')
V.append(('Neon', '#020617', d, neon))

# 9. Engraving: ink lines and hatching on cream
d = ('<pattern id="hatch" width="2.2" height="2.2" patternUnits="userSpaceOnUse" patternTransform="rotate(45)"><line x1="0" y1="0" x2="0" y2="2.2" stroke="#1C1917" stroke-width="0.6"/></pattern>'
     '<pattern id="hatch2" width="1.6" height="1.6" patternUnits="userSpaceOnUse" patternTransform="rotate(-45)"><line x1="0" y1="0" x2="0" y2="1.6" stroke="#1C1917" stroke-width="0.5"/></pattern>'
     '<clipPath id="bulbclip"><path d="' + GLASS + '"/></clipPath>')
ink = '#1C1917'
engr = (f'<path d="{GLASS}" fill="#FEF3C7" stroke="{ink}" stroke-width="1.4"/>'
        f'<g clip-path="url(#bulbclip)"><path d="M58 20 A26 26 0 0 1 80 60 L80 80 L60 80 Z" fill="url(#hatch)" opacity="0.7"/></g>'
        f'<rect x="44" y="68" width="20" height="5" rx="2" fill="url(#hatch2)" stroke="{ink}" stroke-width="1.2"/>'
        f'<rect x="45" y="73" width="18" height="4" rx="2" fill="#FEF3C7" stroke="{ink}" stroke-width="1.2"/><path d="M48 77 H60 L57 81 H51 Z" fill="{ink}"/>'
        f'<rect x="{BOOK["x"]}" y="{BOOK["y"]}" width="{BOOK["w"]}" height="{BOOK["h"]}" rx="1.5" fill="#C2410C" stroke="{ink}" stroke-width="1.2"/>'
        f'<rect x="{BOOK["x"]}" y="{BOOK["y"]}" width="4" height="{BOOK["h"]}" fill="url(#hatch2)" stroke="{ink}" stroke-width="1"/>'
        f'<path d="M{BOOK["x"]+7} {BOOK["y"]+5} H{BOOK["x"]+16} M{BOOK["x"]+8} {BOOK["y"]+8} H{BOOK["x"]+15}" stroke="#FEF3C7" stroke-width="1"/>'
        f'<path d="{BAND}" fill="none" stroke="{ink}" stroke-width="6.4" stroke-linecap="round"/><path d="{BAND}" fill="none" stroke="#FEF3C7" stroke-width="3.6" stroke-linecap="round"/>'
        f'<rect x="23" y="35" width="13" height="22" rx="6" fill="url(#hatch)" stroke="{ink}" stroke-width="1.4"/><rect x="72" y="35" width="13" height="22" rx="6" fill="url(#hatch)" stroke="{ink}" stroke-width="1.4"/>')
V.append(('Engraving', '#F5EBDD', d, engr))

# 10. Frosted glass at night: a translucent bulb over a warm core, gradient sky
gd, gc = glow('#FBBF24', 0.7, 0.3, 42, 'g10')
d = gd + lin('sky', [(0, '#312E81'), (1, '#0F172A')]) + '<filter id="frost"><feGaussianBlur stdDeviation="1.2"/></filter>' \
    + lin('fg', [(0, '#FFFFFF'), (1, '#E0E7FF')]) + rad('core', [(0, '#FEF9C3'), (1, '#FDE047')], cx=0.5, cy=0.5, r=0.5)
frost = (gc + '<circle cx="54" cy="47" r="15" fill="url(#core)" filter="url(#frost)"/>'
         + book('#F97316', '#C2410C') + f'<path d="{GLASS}" fill="#FFFFFF" opacity="0.22" stroke="#FFFFFF" stroke-opacity="0.7" stroke-width="1"/>'
         + base('#A5B4FC', '#818CF8', '#6366F1') + phones('url(#fg)', 'url(#fg)', '#818CF8'))
V.append(('Frosted night', 'url(#sky)', d, frost))

cells = []
for k, (name, bg, defs, art) in enumerate(V):
    col, row = k % 5, k // 5
    x, y = 20 + col * 290, 20 + row * 330
    for size, ox, oy in ((200, x, y), (48, x + 214, y + 152)):
        cells.append(f'<svg x="{ox}" y="{oy}" width="{size}" height="{size}" viewBox="18 18 72 72"><defs>{defs}<clipPath id="c{k}{size}"><rect x="18" y="18" width="72" height="72" rx="20"/></clipPath></defs>'
                     f'<g clip-path="url(#c{k}{size})"><rect width="108" height="108" fill="{bg}"/><g transform="{GROUP}">{art}</g></g></svg>')
    cells.append(f'<text x="{x}" y="{y + 232}" font-family="sans-serif" font-size="20" fill="#E5E7EB">{k + 1}. {name}</text>')
W, H = 20 + 5 * 290, 20 + 2 * 330
open('textures.svg', 'w').write(f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}"><rect width="{W}" height="{H}" fill="#2B2B2B"/>{"".join(cells)}</svg>')
