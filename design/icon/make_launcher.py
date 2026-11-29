# The app icon ("Book behind glass", design/icon/options/bulb3d.py option 4) as Android adaptive-icon
# vector drawables, plus an SVG made from the same shapes to check the conversion.
#   python3 make_launcher.py <res dir> <preview.svg>
# Vector drawables have no skew, filters or relative gradients, so the shapes here are all absolute.
import math, sys

RES = sys.argv[1] if len(sys.argv) > 1 else None
PREVIEW = sys.argv[2] if len(sys.argv) > 2 else 'launcher_preview.svg'
GLASS = 'M44,68 C44,61 34,57 34,46 A20,20 0 1,1 74,46 C74,57 64,61 64,68 Z'
BAND = 'M28.67,46 A25.33,25.33 0 0,1 79.33,46'
# Everything is drawn at 0.87 scale, centred: x' = 0.87x + 7.02, y' = 0.87y + 13.24.
S, TX, TY = 0.87, 54 - 0.87 * 54, 55 - 0.87 * 48


def rr(x, y, w, h, r):
    """A rounded rectangle as path data."""
    r = min(r, w / 2, h / 2)
    return (f'M{x+r:.2f},{y:.2f} H{x+w-r:.2f} A{r:.2f},{r:.2f} 0 0,1 {x+w:.2f},{y+r:.2f} V{y+h-r:.2f} '
            f'A{r:.2f},{r:.2f} 0 0,1 {x+w-r:.2f},{y+h:.2f} H{x+r:.2f} A{r:.2f},{r:.2f} 0 0,1 {x:.2f},{y+h-r:.2f} '
            f'V{y+r:.2f} A{r:.2f},{r:.2f} 0 0,1 {x+r:.2f},{y:.2f} Z')


def circle(cx, cy, r):
    return f'M{cx-r:.2f},{cy:.2f} A{r},{r} 0 1,0 {cx+r:.2f},{cy:.2f} A{r},{r} 0 1,0 {cx-r:.2f},{cy:.2f} Z'


# Shapes in drawing order. fill / stroke: a colour or a gradient; alpha 0..1; clip: clip to the glass;
# move: an offset (dx, dy).
def radial(cx, cy, r, stops):
    return ('radial', cx, cy, r, stops)


def linear(x1, y1, x2, y2, stops):
    return ('linear', x1, y1, x2, y2, stops)


# The look: colours and strengths. Variants (design/icon/options/contrast.py) change these, not the shapes.
LOOK = dict(
    bg='#0B1222', vignette=('#22324C', '#060A13'),
    glow=('#FDE047', 0.75, 0.32, 44),
    glass=['#FFFBD1', '#FFD60A', '#F08C00'], glass_r=26.6,
    thread=('#475569', '#E2E8F0', '#FFFFFF', '#334155'),
    book=('#FF6B00', '#B83A00', '#FFFFFF'), tint=0.1, reflect=0.35, shine=0.75,
    band=('#64748B', '#F8FAFC', '#FFFFFF'), pad='#1E293B',
    outline=('#0B1120', 1.2),  # (colour, width): a dark edge drawn behind every outer shape
)
# Chosen 2026-11-29: option 8 of options/contrast.py (vignette, saturated, crisp metal, outline).


def build(L):
    SHAPES.clear()

    def add(d, fill=None, stroke=None, width=0, alpha=1.0, cap=None, clip=False, move=None):
        SHAPES.append(dict(d=d, fill=fill, stroke=stroke, width=width, alpha=alpha, cap=cap, clip=clip, move=move))

    g = L['glow']
    add(circle(54, 46, g[3]), fill=radial(54, 46, g[3], [(0, g[0], g[1]), (0.55, g[0], g[2]), (1, g[0], 0)]))
    if L['outline']:
        oc, ow = L['outline']
        # Behind everything: the outer shapes stroked wide, so a dark edge shows round them.
        for d in (GLASS, rr(44, 68, 20, 5, 2.5), rr(45, 73, 18, 4.5, 2.25), 'M48,77.5 H60 L57,81.5 H51 Z', rr(23, 35, 13, 22, 6), rr(72, 35, 13, 22, 6)):
            add(d, fill=oc, stroke=oc, width=ow * 2, cap='round')
        add(BAND, stroke=oc, width=6 + ow * 2, cap='round')
    gs = L['glass']
    add(GLASS, fill=radial(54, 44.9, L['glass_r'], [(0, gs[0], 1), (0.5, gs[1], 1), (1, gs[2], 1)]))
    td, tm, th, tt = L['thread']
    for x, y, w, h in ((44, 68, 20, 5), (45, 73, 18, 4.5)):
        add(rr(x, y, w, h, h / 2), fill=td)
        add(rr(x + 0.6, y + 0.3, w - 1.4, h - 1.2, (h - 1.2) / 2), fill=tm)
        add(f'M{x+2},{y+1.1} H{x+w*0.55}', stroke=th, width=0.9, alpha=0.9, cap='round')
    add('M48,77.5 H60 L57,81.5 H51 Z', fill=tt)
    cover, spine, pages = L['book']
    add(rr(43.5, 34, 21, 26, 1.8), fill=cover)
    add(rr(43.5, 34, 3.5, 26, 1), fill=spine)
    add(rr(62, 35.5, 2.5, 23, 0), fill=pages)
    add(rr(49.5, 38, 11, 2, 1), fill='#FFFFFF', alpha=0.8)
    if L['tint']:
        add(rr(43.5, 34, 21, 26, 1.8), fill=gs[1], alpha=L['tint'])
    k = math.tan(math.radians(-8))
    q = [(x + k * y, y) for x, y in [(41, 26), (48, 26), (41, 62), (35, 62)]]
    xs = [p[0] for p in q]
    add('M' + ' L'.join(f'{x:.2f},{y:.2f}' for x, y in q) + ' Z',
        fill=linear(min(xs), 44, max(xs), 44, [(0, '#FFFFFF', 0), (0.5, '#FFFFFF', L['reflect']), (1, '#FFFFFF', 0)]), clip=True)
    add('M39,40 A16,16 0 0,1 52,30', stroke='#FFFFFF', width=3, alpha=L['shine'], cap='round')
    add(circle(38, 45, 1.6), fill='#FFFFFF', alpha=min(1, L['shine'] + 0.05))
    bd, bm, bh = L['band']
    add(BAND, stroke=bd, width=6, cap='round')
    add(BAND, stroke=bm, width=4, cap='round', move=(-0.3, -0.6))
    add('M30,40 A25.33,25.33 0 0,1 60,21.4', stroke=bh, width=1.4, alpha=0.9, cap='round', move=(-0.4, -1.2))
    for x, right in ((23, False), (72, True)):
        y = 35
        px = x + (4.5 if right else 3.5)
        add(rr(x, y, 13, 22, 6), fill=bd)
        add(rr(x + 0.7, y + 0.5, 11, 20, 5.3), fill=bm)
        add(f'M{x+1.9},{y+12} V{y+6} Q{x+1.9},{y+2} {x+6},{y+1.6}', stroke=bh, width=1.2, alpha=0.9, cap='round')
        add(rr(px, y + 4, 5, 14, 2.5), fill=L['pad'])
        add(rr(px + 0.8, y + 5, 1.2, 9, 0.6), fill='#FFFFFF', alpha=0.25)
    return SHAPES


SHAPES = []


# ---------- Android vector drawable ----------
def argb(c, a=1.0):
    return f'#{round(a * 255):02X}{c.lstrip("#").upper()}'


def vd_gradient(g, attr):
    items = ''.join(f'<item android:offset="{o}" android:color="{argb(c, a)}"/>' for o, c, a in g[-1])
    if g[0] == 'radial':
        _, cx, cy, r, _ = g
        head = f'<gradient android:type="radial" android:centerX="{cx}" android:centerY="{cy}" android:gradientRadius="{r}">'
    else:
        _, x1, y1, x2, y2, _ = g
        head = f'<gradient android:type="linear" android:startX="{x1:.2f}" android:startY="{y1}" android:endX="{x2:.2f}" android:endY="{y2}">'
    return f'<aapt:attr name="{attr}">{head}{items}</gradient></aapt:attr>'


def vd_path(s):
    attrs = [f'android:pathData="{s["d"]}"']
    inner = ''
    if s['fill']:
        if isinstance(s['fill'], tuple):
            inner += vd_gradient(s['fill'], 'android:fillColor')
        else:
            attrs.append(f'android:fillColor="{s["fill"]}"')
        if s['alpha'] < 1:
            attrs.append(f'android:fillAlpha="{s["alpha"]}"')
    if s['stroke']:
        attrs += [f'android:strokeColor="{s["stroke"]}"', f'android:strokeWidth="{s["width"]}"']
        if s['alpha'] < 1:
            attrs.append(f'android:strokeAlpha="{s["alpha"]}"')
        if s['cap']:
            attrs.append(f'android:strokeLineCap="{s["cap"]}"')
            attrs.append('android:strokeLineJoin="round"')
    p = f'<path {" ".join(attrs)}>{inner}</path>' if inner else f'<path {" ".join(attrs)}/>'
    if s['move']:
        p = f'<group android:translateX="{s["move"][0]}" android:translateY="{s["move"][1]}">{p}</group>'
    if s['clip']:
        p = f'<group><clip-path android:pathData="{GLASS}"/>{p}</group>'
    return p


def vector(body, comment):
    return (f'<?xml version="1.0" encoding="utf-8"?>\n<!-- {comment}\n     Made by design/icon/make_launcher.py; edit that, not this. -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt"\n'
            '    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">\n'
            f'  <group android:scaleX="{S}" android:scaleY="{S}" android:translateX="{TX:.2f}" android:translateY="{TY:.2f}">\n    '
            + '\n    '.join(body) + '\n  </group>\n</vector>\n')


def write_android(res, look):
    """The adaptive icon's layers: background (a colour, or a vignette drawable), foreground, monochrome."""
    shapes = build(look)
    fg = vector([vd_path(x) for x in shapes],
                'Clever Audiobook Player: a lightbulb head with a book inside the glass and headphones on.')
    # Themed (one colour) icon: the bulb with the book cut out of it, the thread, and the headphones.
    mono = vector([
        f'<path android:fillColor="#FFFFFFFF" android:fillType="evenOdd" android:pathData="{GLASS} {rr(43.5, 34, 21, 26, 1.8)}"/>',
        f'<path android:fillColor="#FFFFFFFF" android:pathData="{rr(44, 68, 20, 5, 2.5)} {rr(45, 73, 18, 4.5, 2.25)} M48,77.5 H60 L57,81.5 H51 Z"/>',
        f'<path android:strokeColor="#FFFFFFFF" android:strokeWidth="6" android:strokeLineCap="round" android:pathData="{BAND}"/>',
        f'<path android:fillColor="#FFFFFFFF" android:pathData="{rr(23, 35, 13, 22, 6)} {rr(72, 35, 13, 22, 6)}"/>',
    ], 'Themed-icon version: one colour, the book cut out of the bulb.')
    open(f'{res}/drawable/ic_launcher_foreground.xml', 'w').write(fg)
    open(f'{res}/drawable/ic_launcher_monochrome.xml', 'w').write(mono)
    open(f'{res}/values/ic_launcher_background.xml', 'w').write(
        f'<?xml version="1.0" encoding="utf-8"?>\n<resources>\n    <color name="ic_launcher_background">{look["bg"]}</color>\n</resources>\n')
    bg_ref = '@color/ic_launcher_background'
    if look['vignette']:
        inner, outer = look['vignette']
        open(f'{res}/drawable/ic_launcher_background.xml', 'w').write(
            '<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by design/icon/make_launcher.py. -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt"\n'
            '    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">\n'
            '  <path android:pathData="M0,0 H108 V108 H0 Z"><aapt:attr name="android:fillColor">'
            f'<gradient android:type="radial" android:centerX="54" android:centerY="50" android:gradientRadius="62">'
            f'<item android:offset="0" android:color="{argb(inner)}"/><item android:offset="1" android:color="{argb(outer)}"/></gradient>'
            '</aapt:attr></path>\n</vector>\n')
        bg_ref = '@drawable/ic_launcher_background'
    import os
    if not look['vignette'] and os.path.exists(f'{res}/drawable/ic_launcher_background.xml'):
        os.remove(f'{res}/drawable/ic_launcher_background.xml')
    for name in ('ic_launcher', 'ic_launcher_round'):
        open(f'{res}/mipmap-anydpi-v26/{name}.xml', 'w').write(
            '<?xml version="1.0" encoding="utf-8"?>\n<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
            f'    <background android:drawable="{bg_ref}" />\n'
            '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
            '    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />\n</adaptive-icon>\n')


# ---------- SVG from the same shapes, to compare with the design ----------
def svg_paint(p, gid, defs):
    if not isinstance(p, tuple):
        return p
    stops = ''.join(f'<stop offset="{o}" stop-color="{c}" stop-opacity="{a}"/>' for o, c, a in p[-1])
    if p[0] == 'radial':
        defs.append(f'<radialGradient id="{gid}" gradientUnits="userSpaceOnUse" cx="{p[1]}" cy="{p[2]}" r="{p[3]}">{stops}</radialGradient>')
    else:
        defs.append(f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" x1="{p[1]}" y1="{p[2]}" x2="{p[3]}" y2="{p[4]}">{stops}</linearGradient>')
    return f'url(#{gid})'


def svg_art(look, prefix='i'):
    """(defs, art) for a 108x108 canvas; ids start with prefix so several icons can share a page."""
    shapes = build(look)
    defs, body = [f'<clipPath id="{prefix}glass"><path d="{GLASS}"/></clipPath>'], []
    for i, x in enumerate(shapes):
        fill = svg_paint(x['fill'], f'{prefix}g{i}', defs) if x['fill'] else 'none'
        a = f'fill="{fill}"'
        if x['fill'] and x['alpha'] < 1:
            a += f' fill-opacity="{x["alpha"]}"'
        if x['stroke']:
            a += (f' stroke="{x["stroke"]}" stroke-width="{x["width"]}"' + (f' stroke-opacity="{x["alpha"]}"' if x['alpha'] < 1 else '')
                  + (f' stroke-linecap="{x["cap"]}" stroke-linejoin="round"' if x['cap'] else ''))
        el = f'<path d="{x["d"]}" {a}/>'
        if x['move']:
            el = f'<g transform="translate({x["move"][0]} {x["move"][1]})">{el}</g>'
        if x['clip']:
            el = f'<g clip-path="url(#{prefix}glass)">{el}</g>'
        body.append(el)
    if look['vignette']:
        defs.append(f'<radialGradient id="{prefix}bg" gradientUnits="userSpaceOnUse" cx="54" cy="50" r="62"><stop offset="0" stop-color="{look["vignette"][0]}"/><stop offset="1" stop-color="{look["vignette"][1]}"/></radialGradient>')
        bg = f'url(#{prefix}bg)'
    else:
        bg = look['bg']
    art = f'<rect width="108" height="108" fill="{bg}"/><g transform="translate({TX:.2f} {TY:.2f}) scale({S})">{"".join(body)}</g>'
    return ''.join(defs), art


if __name__ == '__main__':
    if RES:
        write_android(RES, LOOK)
    d, a = svg_art(LOOK)
    open(PREVIEW, 'w').write(f'<svg xmlns="http://www.w3.org/2000/svg" width="432" height="432" viewBox="0 0 108 108"><defs>{d}</defs>{a}</svg>')
    print('wrote', RES, PREVIEW)
