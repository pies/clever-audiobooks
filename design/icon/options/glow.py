# Ten takes on "Glowing" (a lightbulb head with a book inside and headphones on): headphones higher,
# a bigger book, everything a little smaller so the glow fits. Colours and glow styles vary.
import math
from bulbs import glass, base, closed_book

def phones(col, pad, cy=39, r=22, w=6):
    # Higher on the head than before: the band rides the top of the bulb, cups at the upper sides.
    return (f'<path d="M{54-r} {cy+4} A{r} {r} 0 0 1 {54+r} {cy+4}" fill="none" stroke="{col}" stroke-width="{w}" stroke-linecap="round"/>'
            f'<rect x="{54-r-7}" y="{cy-4}" width="13" height="21" rx="6" fill="{col}"/><rect x="{54-r-3.5}" y="{cy}" width="5" height="13" rx="2.5" fill="{pad}"/>'
            f'<rect x="{54+r-6}" y="{cy-4}" width="13" height="21" rx="6" fill="{col}"/><rect x="{54+r-1.5}" y="{cy}" width="5" height="13" rx="2.5" fill="{pad}"/>')

def rays(col, n=6, r0=30, r1=36, w=3, skip_bottom=True, dots=False):
    out = ''
    for k in range(n):
        a = math.radians(180 + k * (180 if skip_bottom else 360) / (n - 1 if skip_bottom else n))
        if skip_bottom:
            a = math.radians(180 - 25 + k * (230 / (n - 1)))
        c, s = math.cos(a), math.sin(a)
        if dots:
            out += f'<circle cx="{54+(r0+3)*c:.1f}" cy="{46+(r0+3)*s:.1f}" r="2.4" fill="{col}"/>'
        else:
            out += f'<path d="M{54+r0*c:.1f} {46+r0*s:.1f} L{54+r1*c:.1f} {46+r1*s:.1f}" stroke="{col}" stroke-width="{w}" stroke-linecap="round"/>'
    return out

def halo(col):
    return ''.join(f'<circle cx="54" cy="46" r="{r}" fill="{col}" opacity="{o}"/>' for r, o in ((36, 0.10), (31, 0.16), (26, 0.22)))

def burst(col, n=12):
    out = ''
    for k in range(n):
        a = math.radians(k * 360 / n)
        b1, b2 = a - 0.09, a + 0.09
        out += (f'<path d="M{54+24*math.cos(b1):.1f} {46+24*math.sin(b1):.1f} L{54+38*math.cos(a):.1f} {46+38*math.sin(a):.1f} '
                f'L{54+24*math.cos(b2):.1f} {46+24*math.sin(b2):.1f} Z" fill="{col}" opacity="0.55"/>')
    return out

def icon(glow, bulb, base_c, book, ph):
    inner = glow + glass(bulb) + base(*base_c) + closed_book(w=18, h=23, cy=52, cover=book[0], spine=book[1]) + phones(*ph)
    return f'<g transform="translate(54 57) scale(0.8) translate(-54 -54)">{inner}</g>'

V = [
    ('Purple, rays', '#5B21B6', icon(rays('#FDE68A'), '#FEF08A', ('#C4B5FD', '#A78BFA'), ('#7C3AED', '#4C1D95'), ('#1E1B4B', '#6D28D9'))),
    ('Purple, halo', '#5B21B6', icon(halo('#FDE68A'), '#FEF08A', ('#C4B5FD', '#A78BFA'), ('#7C3AED', '#4C1D95'), ('#1E1B4B', '#6D28D9'))),
    ('Navy, orange book', '#1E293B', icon(rays('#FDE047'), '#FDE047', ('#94A3B8', '#64748B'), ('#F97316', '#C2410C'), ('#E2E8F0', '#94A3B8'))),
    ('Teal, dots', '#0F766E', icon(rays('#FEF9C3', n=7, dots=True), '#FEF9C3', ('#99F6E4', '#5EEAD4'), ('#DC2626', '#991B1B'), ('#042F2E', '#0F766E'))),
    ('Orange, blue book', '#EA580C', icon(rays('#FFEDD5', n=7), '#FFF7ED', ('#FED7AA', '#FDBA74'), ('#2563EB', '#1E40AF'), ('#431407', '#9A3412'))),
    ('Night, long rays', '#0F172A', icon(rays("#FDE047", n=8, r0=29, r1=37, w=2.5), '#FDE047', ('#94A3B8', '#64748B'), ('#7C3AED', '#4C1D95'), ('#F472B6', '#FBCFE8'))),
    ('Pink', '#DB2777', icon(rays('#FCE7F3'), '#FEF9C3', ('#FBCFE8', '#F9A8D4'), ('#7C3AED', '#5B21B6'), ('#500724', '#BE185D'))),
    ('Green', '#15803D', icon(halo('#FEF08A'), '#FEF08A', ('#BBF7D0', '#86EFAC'), ('#B91C1C', '#7F1D1D'), ('#052E16', '#166534'))),
    ('Gradient', 'url(#g)', icon(rays('#FEF3C7'), '#FEF08A', ('#C4B5FD', '#A78BFA'), ('#2563EB', '#1E3A8A'), ('#1E1B4B', '#4338CA'))),
    ('Sunburst', '#1E1B4B', icon(burst('#FDE047'), '#FEF08A', ('#A5B4FC', '#818CF8'), ('#E11D48', '#9F1239'), ('#E0E7FF', '#A5B4FC'))),
]
GRAD = '<linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#7C3AED"/><stop offset="1" stop-color="#DB2777"/></linearGradient>'

cells = []
for k, (name, bg, art) in enumerate(V):
    col, row = k % 5, k // 5
    x, y = 20 + col * 290, 20 + row * 330
    for size, ox, oy in ((200, x, y), (48, x + 214, y + 152)):
        cells.append(f'<svg x="{ox}" y="{oy}" width="{size}" height="{size}" viewBox="18 18 72 72"><defs>{GRAD}<clipPath id="c{k}{size}"><rect x="18" y="18" width="72" height="72" rx="20"/></clipPath></defs>'
                     f'<g clip-path="url(#c{k}{size})"><rect width="108" height="108" fill="{bg}"/>{art}</g></svg>')
    cells.append(f'<text x="{x}" y="{y + 232}" font-family="sans-serif" font-size="20" fill="#E5E7EB">{k + 1}. {name}</text>')
W, H = 20 + 5 * 290, 20 + 2 * 330
open('glow.svg', 'w').write(f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}"><rect width="{W}" height="{H}" fill="#2B2B2B"/>{"".join(cells)}</svg>')
