# Ways to make the app icon pop more: same shapes and hues, more contrast.
#   python3 options/contrast.py   (from design/icon) -> options/contrast.svg
import sys, os
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from make_launcher import LOOK, svg_art

DEEP = dict(bg='#0B1222', glow=('#FDE047', 0.75, 0.32, 44))
VIGNETTE = dict(vignette=('#22324C', '#060A13'), glow=('#FDE047', 0.75, 0.32, 44))
SATURATED = dict(glass=['#FFFBD1', '#FFD60A', '#F08C00'], book=('#FF6B00', '#B83A00', '#FFFFFF'), tint=0.1)
CRISP = dict(band=('#64748B', '#F8FAFC', '#FFFFFF'), thread=('#475569', '#E2E8F0', '#FFFFFF', '#334155'), pad='#1E293B')
OUTLINE = dict(outline=('#0B1120', 1.2))

def look(*parts):
    L = dict(LOOK)
    for p in parts:
        L.update(p)
    return L

V = [
    ('1. As now', look()),
    ('2. Deeper background', look(DEEP)),
    ('3. Vignette', look(VIGNETTE)),
    ('4. Saturated', look(SATURATED)),
    ('5. Crisper metal', look(CRISP)),
    ('6. Dark outline', look(OUTLINE)),
    ('7. Deep + saturated + crisp', look(DEEP, SATURATED, CRISP)),
    ('8. Vignette + saturated + crisp + outline', look(VIGNETTE, SATURATED, CRISP, OUTLINE)),
]

cells = []
for n, (name, L) in enumerate(V):
    col, row = n % 4, n // 4
    x, y = 20 + col * 300, 20 + row * 330
    for size, ox, oy in ((200, x, y), (48, x + 214, y + 152)):
        d, a = svg_art(L, prefix=f'v{n}s{size}')
        cells.append(f'<svg x="{ox}" y="{oy}" width="{size}" height="{size}" viewBox="18 18 72 72"><defs>{d}<clipPath id="c{n}{size}"><rect x="18" y="18" width="72" height="72" rx="20"/></clipPath></defs>'
                     f'<g clip-path="url(#c{n}{size})">{a}</g></svg>')
    cells.append(f'<text x="{x}" y="{y + 232}" font-family="sans-serif" font-size="17" fill="#E5E7EB">{name}</text>')
W, H = 20 + 4 * 300, 20 + 2 * 330
out = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'contrast.svg')
open(out, 'w').write(f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}"><rect width="{W}" height="{H}" fill="#2B2B2B"/>{"".join(cells)}</svg>')
