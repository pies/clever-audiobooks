# Ten icon ideas for "Clever Audiobook Player": 108x108 adaptive-icon canvases (content inside the
# middle 72), shown on one sheet in a rounded-square mask, large and small.
D = {}

def phones(cx, cy, r, w=7, col='#1F2937', cup='#1F2937', pad='#4B5563'):
    """Headphones over a head of radius r centred at (cx, cy)."""
    return (f'<path d="M{cx-r} {cy} A{r} {r} 0 0 1 {cx+r} {cy}" fill="none" stroke="{col}" stroke-width="{w}" stroke-linecap="round"/>'
            f'<rect x="{cx-r-7}" y="{cy-4}" width="14" height="22" rx="6" fill="{cup}"/><rect x="{cx-r-3}" y="{cy}" width="6" height="14" rx="3" fill="{pad}"/>'
            f'<rect x="{cx+r-7}" y="{cy-4}" width="14" height="22" rx="6" fill="{cup}"/><rect x="{cx+r-3}" y="{cy}" width="6" height="14" rx="3" fill="{pad}"/>')

# 1. Owl with headphones (the wise listener)
D['Owl listener'] = ('#14B8A6', f'''
  <ellipse cx="54" cy="60" rx="24" ry="26" fill="#7C4A2D"/>
  <ellipse cx="54" cy="67" rx="15" ry="16" fill="#E9C9A0"/>
  <path d="M33 40 L38 30 L44 38 Z M75 40 L70 30 L64 38 Z" fill="#7C4A2D"/>
  <circle cx="45" cy="50" r="9" fill="#FFF"/><circle cx="63" cy="50" r="9" fill="#FFF"/>
  <circle cx="46" cy="51" r="4.5" fill="#111"/><circle cx="62" cy="51" r="4.5" fill="#111"/>
  <path d="M50 58 L58 58 L54 64 Z" fill="#F59E0B"/>
  {phones(54, 50, 27)}''')

# 2. Open book wearing headphones
D['Book with headphones'] = ('#F97316', f'''
  <path d="M28 46 Q41 40 54 46 Q67 40 80 46 V78 Q67 72 54 78 Q41 72 28 78 Z" fill="#FFF7ED"/>
  <path d="M54 46 V78" stroke="#FDBA74" stroke-width="2"/>
  <path d="M33 53 H49 M33 59 H49 M33 65 H46 M59 53 H75 M59 59 H75 M59 65 H72" stroke="#FDBA74" stroke-width="2.5" stroke-linecap="round"/>
  {phones(54, 52, 30, col='#7C2D12', cup='#7C2D12', pad='#C2410C')}''')

# 3. Book spines as an equaliser
bars = [(30, 30, '#F43F5E'), (41, 46, '#F59E0B'), (52, 22, '#10B981'), (63, 38, '#3B82F6'), (74, 28, '#A855F7')]
D['Spine equaliser'] = ('#0F172A', ''.join(
    f'<rect x="{x}" y="{82-h}" width="9" height="{h}" rx="2" fill="{c}"/><rect x="{x+1.5}" y="{82-h+5}" width="6" height="2" fill="#FFFFFF" opacity="0.6"/>'
    for x, h, c in bars) + '<rect x="27" y="82" width="59" height="3" rx="1.5" fill="#CBD5E1"/>')

# 4. Open book with a play button
D['Play book'] = ('#7C3AED', '''
  <path d="M26 40 Q40 34 54 41 Q68 34 82 40 V76 Q68 70 54 77 Q40 70 26 76 Z" fill="#F5F3FF"/>
  <path d="M54 41 V77" stroke="#C4B5FD" stroke-width="2"/>
  <circle cx="54" cy="58" r="15" fill="#7C3AED"/>
  <path d="M49 50 L62 58 L49 66 Z" fill="#FFFFFF"/>''')

# 5. A bright idea: a bulb with sound waves inside
D['Bright idea'] = ('#1E293B', '''
  <circle cx="54" cy="48" r="20" fill="#FDE047"/>
  <path d="M44 62 Q54 70 64 62 V70 H44 Z" fill="#FDE047"/>
  <rect x="45" y="70" width="18" height="5" rx="2" fill="#94A3B8"/><rect x="47" y="76" width="14" height="4" rx="2" fill="#94A3B8"/>
  <path d="M42 48 H45 M47 42 V54 M51 38 V58 M55 43 V53 M59 40 V56 M63 46 V50 M66 48 H66" stroke="#92400E" stroke-width="2.6" stroke-linecap="round"/>''')

# 6. A bookmark with a play button
D['Bookmark play'] = ('#FEF3C7', '''
  <path d="M40 28 H68 V82 L54 70 L40 82 Z" fill="#DC2626"/>
  <path d="M49 40 L62 48 L49 56 Z" fill="#FFFFFF"/>''')

# 7. A clever book: headphones and a spark
D['Smart book'] = ('#312E81', f'''
  <rect x="34" y="44" width="40" height="36" rx="4" fill="#60A5FA"/>
  <rect x="34" y="44" width="7" height="36" rx="2" fill="#2563EB"/>
  <rect x="70" y="47" width="4" height="30" fill="#EFF6FF"/>
  {phones(54, 50, 24, col='#E0E7FF', cup='#E0E7FF', pad='#A5B4FC')}
  <path d="M76 26 L78.5 33 L85 35.5 L78.5 38 L76 45 L73.5 38 L67 35.5 L73.5 33 Z" fill="#FDE047"/>''')

# 8. Sound coming out of a book
D['Sound pages'] = ('#16A34A', '''
  <path d="M24 44 Q34 40 44 45 V77 Q34 72 24 76 Z" fill="#F0FDF4"/>
  <path d="M44 45 Q54 40 64 44 V76 Q54 72 44 77 Z" fill="#DCFCE7"/>
  <path d="M70 50 Q75 60 70 70 M77 45 Q85 60 77 75" fill="none" stroke="#F0FDF4" stroke-width="4" stroke-linecap="round"/>''')

# 9. Resumes where you left off: a progress ring around a book
D['Resume ring'] = ('#111827', '''
  <circle cx="54" cy="54" r="27" fill="none" stroke="#374151" stroke-width="6"/>
  <path d="M54 27 A27 27 0 1 1 27 54" fill="none" stroke="#22D3EE" stroke-width="6" stroke-linecap="round"/>
  <rect x="44" y="42" width="20" height="25" rx="2" fill="#F9FAFB"/><rect x="44" y="42" width="4" height="25" fill="#22D3EE"/>
  <path d="M52 49 L60 54.5 L52 60 Z" fill="#111827"/>''')

# 10. Sleepy moon with headphones (the sleep timer)
D['Sleepy moon'] = ('#1E1B4B', f'''
  <path d="M66 32 A24 24 0 1 0 74 70 A19 19 0 1 1 66 32 Z" fill="#FDE68A"/>
  <path d="M42 56 Q45 59 48 56" fill="none" stroke="#92400E" stroke-width="2.4" stroke-linecap="round"/>
  <circle cx="70" cy="34" r="1.6" fill="#FFF"/><circle cx="80" cy="46" r="1.2" fill="#FFF"/><circle cx="34" cy="30" r="1.4" fill="#FFF"/>
  {phones(52, 54, 22, col='#C7D2FE', cup='#818CF8', pad='#C7D2FE')}''')

cells = []
for k, (name, (bg, art)) in enumerate(D.items()):
    col, row = k % 5, k // 5
    x, y = 20 + col * 290, 20 + row * 330
    icon = f'<rect width="108" height="108" fill="{bg}"/>{art}'
    for size, ox, oy in ((200, x, y), (48, x + 214, y + 152)):
        cells.append(f'<svg x="{ox}" y="{oy}" width="{size}" height="{size}" viewBox="18 18 72 72"><defs><clipPath id="c{k}{size}"><rect x="18" y="18" width="72" height="72" rx="20"/></clipPath></defs><g clip-path="url(#c{k}{size})">{icon}</g></svg>')
    cells.append(f'<text x="{x}" y="{y + 232}" font-family="sans-serif" font-size="20" fill="#E5E7EB">{k + 1}. {name}</text>')
W, H = 20 + 5 * 290, 20 + 2 * 330
open('sheet.svg', 'w').write(f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}"><rect width="{W}" height="{H}" fill="#2B2B2B"/>{"".join(cells)}</svg>')
print(W, H)
