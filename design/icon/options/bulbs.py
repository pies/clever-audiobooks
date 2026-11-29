# Ten takes on one idea: a lightbulb as a head, a book inside the glass, headphones on it.
# 108x108 adaptive-icon canvases; the content sits in the middle 72.

def glass(fill, stroke=None, sw=0):
    s = f' stroke="{stroke}" stroke-width="{sw}" stroke-linejoin="round"' if stroke else ''
    # A round bulb narrowing to a neck at y 68.
    return f'<path d="M44 68 C44 61 34 57 34 46 A20 20 0 1 1 74 46 C74 57 64 61 64 68 Z" fill="{fill}"{s}/>'

def base(c1='#94A3B8', c2='#64748B'):
    return (f'<rect x="44" y="68" width="20" height="5" rx="2" fill="{c1}"/>'
            f'<rect x="45" y="73" width="18" height="4" rx="2" fill="{c2}"/>'
            f'<path d="M48 77 H60 L57 81 H51 Z" fill="{c2}"/>')

def phones(col='#1F2937', cup=None, pad='#4B5563', cy=46, r=22, w=6):
    cup = cup or col
    return (f'<path d="M{54-r} {cy} A{r} {r} 0 0 1 {54+r} {cy}" fill="none" stroke="{col}" stroke-width="{w}" stroke-linecap="round"/>'
            f'<rect x="{54-r-7}" y="{cy-5}" width="13" height="21" rx="6" fill="{cup}"/><rect x="{54-r-3.5}" y="{cy-1}" width="5" height="13" rx="2.5" fill="{pad}"/>'
            f'<rect x="{54+r-6}" y="{cy-5}" width="13" height="21" rx="6" fill="{cup}"/><rect x="{54+r-1.5}" y="{cy-1}" width="5" height="13" rx="2.5" fill="{pad}"/>')

def open_book(cx=54, cy=50, w=24, h=14, page='#FFFFFF', line='#CBD5E1', spine=None):
    x0, x1 = cx - w / 2, cx + w / 2
    s = (f'<path d="M{x0} {cy-h/2+2} Q{cx-w/4} {cy-h/2-1} {cx} {cy-h/2+2} Q{cx+w/4} {cy-h/2-1} {x1} {cy-h/2+2} '
         f'V{cy+h/2} Q{cx+w/4} {cy+h/2-3} {cx} {cy+h/2} Q{cx-w/4} {cy+h/2-3} {x0} {cy+h/2} Z" fill="{page}"/>')
    s += f'<path d="M{cx} {cy-h/2+2} V{cy+h/2}" stroke="{spine or line}" stroke-width="1.4"/>'
    for k in range(3):
        y = cy - h / 2 + 5 + k * 3.2
        s += f'<path d="M{x0+3} {y} H{cx-3} M{cx+3} {y} H{x1-3}" stroke="{line}" stroke-width="1.3" stroke-linecap="round"/>'
    return s

def closed_book(cx=54, cy=50, w=15, h=19, cover='#2563EB', spine='#1E40AF', pages='#F8FAFC'):
    x, y = cx - w / 2, cy - h / 2
    return (f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="1.8" fill="{cover}"/>'
            f'<rect x="{x}" y="{y}" width="3.5" height="{h}" rx="1" fill="{spine}"/>'
            f'<rect x="{x+w-2.5}" y="{y+1.5}" width="2.5" height="{h-3}" fill="{pages}"/>'
            f'<rect x="{x+6}" y="{y+4}" width="{w-10}" height="2" rx="1" fill="{pages}" opacity="0.8"/>')

V = []
# 1. Classic: yellow bulb, open book, dark headphones
V.append(('Classic', '#1E293B', glass('#FDE047') + base() + open_book(line='#FCD34D', page='#FFFBEB') + phones('#E2E8F0', pad='#94A3B8')))
# 2. Glowing: rays around, a closed book inside
rays = ''.join(f'<path d="M{54+30*c:.1f} {46+30*s:.1f} L{54+37*c:.1f} {46+37*s:.1f}" stroke="#FDE68A" stroke-width="3" stroke-linecap="round"/>'
               for c, s in [(-1, 0), (1, 0), (-0.71, -0.71), (0.71, -0.71), (-0.9, 0.45), (0.9, 0.45)])
V.append(('Glowing', '#5B21B6', rays + glass('#FEF08A') + base('#C4B5FD', '#A78BFA') + closed_book(cover='#7C3AED', spine='#4C1D95') + phones('#1E1B4B', pad='#6D28D9')))
# 3. Line art on teal
V.append(('Line art', '#0D9488', glass('none', '#F0FDFA', 3.5) + '<path d="M46 70 H62 M47 75 H61 M50 80 H58" stroke="#F0FDFA" stroke-width="3" stroke-linecap="round"/>'
          + open_book(page='#FB923C', line='#FED7AA', spine='#EA580C') + phones('#F0FDFA', pad='#99F6E4', w=3.5)))
# 4. The filament is a book: pages fanning out from the spine
fan = ''.join(f'<path d="M54 60 Q{54+d*0.6:.1f} 48 {54+d:.1f} {40+abs(d)*0.18:.1f}" fill="none" stroke="#B45309" stroke-width="2.2" stroke-linecap="round"/>' for d in (-14, -8, -3, 3, 8, 14))
V.append(('Page filament', '#EA580C', glass('#FFEDD5') + base('#FDBA74', '#C2410C') + fan + '<path d="M44 60 Q54 56 64 60" fill="none" stroke="#B45309" stroke-width="2.6" stroke-linecap="round"/>' + phones('#431407', pad='#9A3412')))
# 5. Sound waves out of the book
V.append(('Speaking book', '#15803D', glass('#ECFCCB') + base('#BBF7D0', '#4ADE80') + open_book(cy=52, page='#FFFFFF', line='#86EFAC')
          + '<path d="M60 38 Q64 42 60 46 M64 35 Q70 42 64 49" fill="none" stroke="#16A34A" stroke-width="2" stroke-linecap="round"/>' + phones('#052E16', pad='#166534')))
# 6. Tilted, playful
V.append(('Tilted', '#DC2626', '<g transform="rotate(-14 54 58)">' + glass('#FEF9C3') + base('#FECACA', '#F87171') + closed_book(cover='#F59E0B', spine='#B45309') + phones('#450A0A', pad='#B91C1C') + '</g>'))
# 7. Music notes rising out of the headphones
notes = ('<path d="M80 30 V22 L86 20 V28" fill="none" stroke="#F9A8D4" stroke-width="2"/><circle cx="78.5" cy="30" r="2.5" fill="#F9A8D4"/><circle cx="84.5" cy="28" r="2.5" fill="#F9A8D4"/>'
         '<path d="M27 28 V21" stroke="#F9A8D4" stroke-width="2"/><circle cx="25.5" cy="28" r="2.5" fill="#F9A8D4"/>')
V.append(('Music notes', '#0F172A', glass('#FDE047') + base() + open_book(page='#FFFFFF', line='#F472B6', spine='#DB2777') + phones('#F472B6', cup='#DB2777', pad='#FBCFE8') + notes))
# 8. One colour: a white silhouette with the book cut out
V.append(('Silhouette', '#2563EB', glass('#FFFFFF') + base('#FFFFFF', '#DBEAFE') + open_book(page='#2563EB', line='#93C5FD', spine='#1D4ED8') + phones('#FFFFFF', pad='#BFDBFE')))
# 9. A stack of books inside
stack = ('<rect x="43" y="52" width="22" height="6" rx="1.5" fill="#2563EB"/><rect x="45" y="46" width="19" height="6" rx="1.5" fill="#DC2626"/>'
         '<rect x="44" y="40" width="20" height="6" rx="1.5" fill="#16A34A"/><path d="M46 43 H50 M47 49 H51 M45 55 H49" stroke="#FFFFFF" stroke-width="1.2" opacity="0.8"/>')
V.append(('Book stack', '#F59E0B', glass('#FFFBEB') + base('#78716C', '#57534E') + stack + phones('#292524', pad='#78716C')))
# 10. A book whose cover is a play button
V.append(('Play book', '#0891B2', glass('#CFFAFE') + base('#A5F3FC', '#22D3EE') + closed_book(w=18, h=21, cover='#0E7490', spine='#155E75')
          + '<path d="M52 45 L60 50.5 L52 56 Z" fill="#FFFFFF"/>' + phones('#083344', pad='#0E7490')))

cells = []
for k, (name, bg, art) in enumerate(V):
    col, row = k % 5, k // 5
    x, y = 20 + col * 290, 20 + row * 330
    icon = f'<rect width="108" height="108" fill="{bg}"/>{art}'
    for size, ox, oy in ((200, x, y), (48, x + 214, y + 152)):
        cells.append(f'<svg x="{ox}" y="{oy}" width="{size}" height="{size}" viewBox="18 18 72 72"><defs><clipPath id="c{k}{size}"><rect x="18" y="18" width="72" height="72" rx="20"/></clipPath></defs><g clip-path="url(#c{k}{size})">{icon}</g></svg>')
    cells.append(f'<text x="{x}" y="{y + 232}" font-family="sans-serif" font-size="20" fill="#E5E7EB">{k + 1}. {name}</text>')
W, H = 20 + 5 * 290, 20 + 2 * 330
open('bulbs.svg', 'w').write(f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}"><rect width="{W}" height="{H}" fill="#2B2B2B"/>{"".join(cells)}</svg>')
