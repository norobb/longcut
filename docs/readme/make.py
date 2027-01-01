"""Draws the README art: hero, plate buttons, the "how it works" post and the runner.

    uv run --with fonttools python docs/readme/make.py

Text becomes paths (National Park, OFL), because an SVG shown through <img> cannot load fonts.
The route and its numbers come from web/data/new-york/routes.json.
Only images: the GitHub app on a phone shows GeoJSON, STL and Mermaid blocks as plain code.
"""
import json, math, re
from pathlib import Path
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / 'docs/readme'
BLAZE, INK = '#FFCB1F', '#15181A'
THEMES = {
    'light': dict(ink=INK, ground='#EDF0EA', high='#E0E5DC', post='#59615B', water='#1B6CA8'),
    'dark': dict(ink='#F1F3EE', ground='#111412', high='#2A302B', post='#A3ACA4', water='#7DB9E8'),
}
FONTS = {w: instantiateVariableFont(TTFont(ROOT / 'brand/NationalPark.ttf'), {'wght': w}) for w in (600, 800)}


def text(s, size, x, y, fill, wght=800):
    """Path for `s` with its baseline at x, y; returns (svg, width)."""
    f = FONTS[wght]
    gs, cmap, k = f.getGlyphSet(), f.getBestCmap(), size / f['head'].unitsPerEm
    pen, start = SVGPathPen(gs, ntos=lambda v: f'{v:.1f}'.removesuffix('.0')), x
    for c in s:
        g = gs[cmap[ord(c)]]
        g.draw(TransformPen(pen, (k, 0, 0, -k, x, y)))
        x += g.width * k
    return f'<path d="{pen.getCommands()}" fill="{fill}"/>', x - start


def plate(x, y, w, h, fill, extra=''):
    """Sign with a pointed end: 6 px corners, point depth 0.28 x height."""
    d, r = 0.28 * h, 6
    return (f'<path d="M{x+r} {y}H{x+w-d}L{x+w} {y+h/2}L{x+w-d} {y+h}H{x+r}Q{x} {y+h} {x} {y+h-r}'
            f'V{y+r}Q{x} {y} {x+r} {y}Z" fill="{fill}"{extra}/>')


def simplify(pts, eps):
    """Douglas-Peucker."""
    if len(pts) < 3:
        return pts
    (ax, ay), (bx, by) = pts[0], pts[-1]
    dx, dy = bx - ax, by - ay
    n = math.hypot(dx, dy) or 1e-12
    far, i = max((abs(dy * (x - ax) - dx * (y - ay)) / n, i) for i, (x, y) in enumerate(pts[1:-1], 1))
    if far <= eps:
        return [pts[0], pts[-1]]
    return simplify(pts[:i + 1], eps)[:-1] + simplify(pts[i:], eps)


DATA = json.loads((ROOT / 'web/data/new-york/routes.json').read_text())
ROUTES = {r['kind']: r for r in DATA['sets']['foot']['12']}
MINUTES = {k: round(r['dur_s'] / 60) for k, r in ROUTES.items()}


def project(box):
    """Both routes turned so that start to end runs left to right, fitted into box."""
    a, b = DATA['from']['at'], DATA['to']['at']
    k = math.cos(math.radians(a[0]))
    ang = math.atan2(b[0] - a[0], (b[1] - a[1]) * k)
    c, s = math.cos(ang), math.sin(ang)
    def turn(p):
        x, y = (p[1] - a[1]) * k, p[0] - a[0]
        return x * c + y * s, x * s - y * c
    raw = {n: [turn(p) for p in ROUTES[n]['line']] for n in ('scenic', 'direct')}
    xs, ys = zip(*(p for l in raw.values() for p in l))
    x0, y0, w, h = box
    f = min(w / (max(xs) - min(xs)), h / (max(ys) - min(ys)))
    ox, oy = x0 + (w - f * (max(xs) - min(xs))) / 2, y0 + (h - f * (max(ys) - min(ys))) / 2
    return {n: simplify([(ox + f * (x - min(xs)), oy + f * (y - min(ys))) for x, y in l], 1.2) for n, l in raw.items()}


def d_of(pts):
    return 'M' + 'L'.join(f'{x:.1f} {y:.1f}' for x, y in pts)


def hero(t):
    lines = project((48, 208, 500, 176))
    b = [f'<rect width="1000" height="420" rx="20" fill="{t["ground"]}"/>']
    # Mark and name (mark geometry: brand/mark.py).
    b.append(f'<g transform="translate(14 8) scale(1.25)" fill="{t["ink"]}" stroke="{t["ink"]}" stroke-width="2.4" stroke-linejoin="round">'
             '<path d="M31 29H46V44A19 19 0 0 0 65 63H67L78 70.5L67 78H65A34 34 0 0 1 31 44Z"/><path d="M66 30L76 43L66 56L56 43Z"/></g>')
    b.append(text('Longcut', 100, 146, 104, t['ink'])[0])
    b.append(text('Take the long way.', 42, 50, 168, t['ink'])[0])
    # Track: thick where beautiful, thin where ordinary.
    sc, di = d_of(lines['scenic']), d_of(lines['direct'])
    b.append(f'<g fill="none" stroke-linecap="round" stroke-linejoin="round">'
             f'<path class="fade" d="{di}" stroke="{t["post"]}" stroke-width="3"/>'
             f'<path class="draw" pathLength="1" d="{sc}" stroke="{INK}" stroke-width="13"/>'
             f'<path class="draw" pathLength="1" d="{sc}" stroke="{BLAZE}" stroke-width="7"/></g>')
    (ax, ay), (zx, zy) = lines['scenic'][0], lines['scenic'][-1]
    b.append(f'<circle cx="{ax:.1f}" cy="{ay:.1f}" r="10" fill="{t["water"]}" stroke="#fff" stroke-width="3"/>')
    b.append(f'<g class="fade"><path d="M{zx:.1f} {zy:.1f}v-36" stroke="{t["ink"]}" stroke-width="5" stroke-linecap="round"/>'
             + plate(round(zx) - 9, round(zy) - 40, 34, 20, BLAZE, f' stroke="{INK}" stroke-width="2"') + '</g>')
    b.append(f'<circle class="walker" r="7" fill="{t["water"]}" stroke="#fff" stroke-width="2.5">'
             f'<animateMotion dur="14s" begin="2s" repeatCount="indefinite" path="{sc}"/></circle>')
    b.append(text(f'{DATA["from"]["name"]} to {DATA["to"]["name"]}, New York, on foot', 20, 50, 402, t['post'], 600)[0])
    # Post with the three plates.
    b.append(f'<rect x="594" y="46" width="16" height="374" rx="2" fill="{t["post"]}"/><path d="M592 50L602 36L612 50Z" fill="{t["post"]}"/>')
    blaze = {'scenic': '<path d="M0 -11L9 0L0 11L-9 0Z"/>',
             'balanced': '<path d="M-8 -10h6v20h-6zM2 -10h6v20h-6z"/>',
             'direct': '<path d="M-3 -10h6v20h-6z"/>'}
    for i, (kind, label) in enumerate((('scenic', 'Scenic'), ('balanced', 'Balanced'), ('direct', 'Direct'))):
        y, on = 68 + i * 100, kind == 'scenic'
        ink = INK if on else t['ink']
        time = f'{MINUTES[kind]} min'
        width = text(time, 44, 0, 0, ink)[1]
        km = f'{ROUTES[kind]["len_m"] / 1000:.1f} km'
        b.append(f'<g class="plate p{i}">'
                 + plate(580, y + 3, 400, 80, '#000', ' opacity=".18"')
                 + plate(580, y, 400, 80, BLAZE if on else t['high'])
                 + f'<g transform="translate(634 {y+28})" fill="{ink}">{blaze[kind]}</g>'
                 + text(label, 27, 656, y + 37, ink)[0]
                 + text(km, 22, 656, y + 64, ink, 600)[0]
                 + text(time, 44, 936 - width, y + 56, ink)[0] + '</g>')
    css = """
.draw{stroke-dasharray:1;animation:draw 1.8s cubic-bezier(.4,0,.2,1) .2s both}
.plate{transform-origin:602px 110px;animation:swing .9s ease-out both}
.p0{animation-delay:.2s}.p1{transform-origin:602px 210px;animation-delay:.45s}.p2{transform-origin:602px 310px;animation-delay:.7s}
.fade{animation:fade .6s ease 1.6s both}
.walker{animation:fade .4s ease 2s both}
@keyframes draw{from{stroke-dashoffset:1}to{stroke-dashoffset:0}}
@keyframes swing{0%{opacity:0;transform:translateY(-22px) rotate(-2.5deg)}45%{opacity:1;transform:rotate(2.5deg)}70%{transform:rotate(-1.2deg)}100%{transform:none}}
@keyframes fade{from{opacity:0}}
@media (prefers-reduced-motion:reduce){.draw,.plate,.fade{animation:fade .8s ease both}.walker{display:none}}"""
    label = (f'Longcut. Take the long way. {DATA["from"]["name"]} to {DATA["to"]["name"]} on foot: scenic {MINUTES["scenic"]} minutes, '
             f'balanced {MINUTES["balanced"]}, direct {MINUTES["direct"]}.')
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1000 420" width="1000" height="420" role="img" aria-label="{label}">'
            f'<style>{css}</style>{"".join(b)}</svg>')


def button(label, fill, ink):
    """Call to action: a plate with `label`."""
    w = math.ceil(text(label, 22, 0, 0, ink)[1]) + 46
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w+6} 50" width="{w+6}" height="50" role="img" aria-label="{label}">'
            + plate(0, 4, w, 44, '#000', ' opacity=".22"') + plate(0, 2, w, 44, fill) + text(label, 22, 17, 32, ink)[0] + '</svg>')


# Title, what it does, highlighted.
STEPS = (('Open data', 'OpenStreetMap, height, land cover, trees', False),
         ('Packer', 'builds a region, rates it for beauty', False),
         ('Region file', 'routes, search, map, relief', False),
         ('Rust core', 'plans, guides, searches', True),
         ('Your screen', 'Android, iPhone or browser', False))


def how(t):
    """The way from the data to the screen, as plates down a post. Narrow, so a phone can read it."""
    h = 104 * len(STEPS) + 24
    b = [f'<rect width="600" height="{h}" rx="20" fill="{t["ground"]}"/>',
         f'<rect x="44" y="34" width="14" height="{h - 34}" rx="2" fill="{t["post"]}"/><path d="M42 38L51 24L60 38Z" fill="{t["post"]}"/>']
    for i, (title, sub, on) in enumerate(STEPS):
        y, ink = 24 + i * 104, INK if on else t['ink']
        b.append(plate(32, y + 3, 544, 80, '#000', ' opacity=".18"') + plate(32, y, 544, 80, BLAZE if on else t['high'])
                 + text(title, 30, 76, y + 36, ink)[0] + text(sub, 22, 76, y + 65, ink, 600)[0])
    label = 'How it works: ' + '. '.join(f'{title}: {sub}' for title, sub, _ in STEPS) + '.'
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 600 {h}" width="600" height="{h}" role="img" aria-label="{label}">'
            f'{"".join(b)}</svg>')


def runner(t, dark):
    """Our own little runner, taking the long way: trees and signs go by, the legs do the work."""
    skin, red, moss = '#C98F65', '#BE2F26' if not dark else '#FF9A8E', '#2C7548' if not dark else '#83C99A'
    legs, far = t['ink'], t['post']

    def limb(cls, at, upper, lower, colour, width, foot=''):
        """Two segments with a joint, each turned by its own animation."""
        return (f'<g transform="translate({at[0]} {at[1]})" stroke="{colour}" stroke-width="{width}" stroke-linecap="round">'
                f'<g class="{cls}1"><path d="M0 0V{upper}"/><g transform="translate(0 {upper})">'
                f'<g class="{cls}2"><path d="M0 0V{lower}"/>{foot}</g></g></g></g>')

    shoe = f'<path d="M0 26h9" stroke="{red}" stroke-width="7" fill="none"/>'
    tree = lambda x, h: (f'<path d="M{x} 170v-14" stroke="{t["post"]}" stroke-width="5"/>'
                         f'<path d="M{x} {156-h}L{x+h*0.4:.0f} 158H{x-h*0.4:.0f}Z" fill="{moss}" stroke="{moss}" stroke-width="5" stroke-linejoin="round"/>')
    strip = (tree(40, 46) + tree(76, 30) + tree(262, 38) + tree(470, 54) + tree(508, 28)
             + f'<rect x="372" y="88" width="8" height="82" rx="2" fill="{t["post"]}"/>'
             + plate(360, 96, 74, 24, BLAZE) + plate(360, 124, 60, 20, t['high'])
             + f'<path d="M120 142q18 -8 36 0t36 0t36 0" fill="none" stroke="{t["water"]}" stroke-width="4" stroke-linecap="round"/>')
    body = (limb('rleg', (252, 120), 24, 26, far, 10, shoe)
            + limb('rarm', (258, 90), 18, 17, far, 8)
            # backpack with the Longcut diamond, jacket, head
            + f'<rect x="232" y="86" width="22" height="30" rx="8" fill="{t["post"]}"/><path d="M243 93l7 8l-7 8l-7 -8z" fill="{BLAZE}"/>'
            + f'<path d="M253 119L261 90" stroke="{moss}" stroke-width="22" stroke-linecap="round"/>'
            + f'<circle cx="267" cy="66" r="15" fill="{skin}"/>'
            + f'<path d="M252 65Q252 49 268 50Q281 51 282 62Q268 54 259 62Q258 70 253 73Z" fill="{INK if not dark else "#5A4334"}"/>'
            + f'<circle cx="275" cy="67" r="2" fill="{INK}"/>'
            + f'<path d="M253 60L282 59" stroke="{red}" stroke-width="6" stroke-linecap="round"/>'
            + f'<g transform="translate(253 60)" fill="none" stroke="{red}" stroke-width="4" stroke-linecap="round">'
              '<path class="tail" d="M0 0Q-14 -6 -30 2"/><path class="tail late" d="M0 2Q-12 6 -24 14"/></g>'
            + limb('lleg', (252, 120), 24, 26, legs, 10, shoe)
            + limb('larm', (258, 90), 18, 17, moss, 8, f'<circle cy="18" r="4.5" fill="{skin}" stroke="none"/>'))
    css = """
.go{animation:go 5s linear infinite}
.bob{animation:bob .36s ease-in-out infinite alternate}
.lleg1,.rleg1{animation:thigh .72s linear infinite}.lleg2,.rleg2{animation:shin .72s linear infinite}
.larm1,.rarm1{animation:arm .72s ease-in-out infinite}.larm2,.rarm2{transform:rotate(-85deg)}
.rleg1,.rleg2{animation-delay:-.36s}.larm1{animation-delay:-.36s}
.tail{animation:flap .3s ease-in-out infinite alternate}.late{animation-delay:-.15s}
@keyframes go{to{transform:translateX(-600px)}}
@keyframes bob{to{transform:translateY(-5px)}}
@keyframes thigh{0%,100%{transform:rotate(-40deg)}25%{transform:rotate(0deg)}50%{transform:rotate(38deg)}75%{transform:rotate(-8deg)}}
@keyframes shin{0%,100%{transform:rotate(15deg)}25%{transform:rotate(25deg)}50%{transform:rotate(45deg)}75%{transform:rotate(105deg)}}
@keyframes arm{0%,100%{transform:rotate(45deg)}50%{transform:rotate(-40deg)}}
@keyframes flap{from{transform:rotate(-9deg)}to{transform:rotate(9deg)}}
@media (prefers-reduced-motion:reduce){*{animation-play-state:paused!important}}"""
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 600 200" width="600" height="200" role="img" '
            f'aria-label="A runner with a red headband takes the long way past trees, water and a signpost.">'
            f'<style>{css}</style><clipPath id="c"><rect width="600" height="200" rx="20"/></clipPath><g clip-path="url(#c)">'
            f'<rect width="600" height="200" fill="{t["ground"]}"/>'
            f'<g class="go">{strip}<g transform="translate(600 0)">{strip}</g></g>'
            f'<path d="M0 174H600" stroke="{t["post"]}" stroke-width="3"/><path d="M0 186H600" stroke="{BLAZE}" stroke-width="6" stroke-dasharray="30 20"/>'
            f'<g class="bob" fill="none"><g fill="{t["ink"]}">{body}</g></g></g></svg>')


if __name__ == '__main__':
    for name, theme in THEMES.items():
        (OUT / f'hero-{name}.svg').write_text(hero(theme))
        (OUT / f'how-{name}.svg').write_text(how(theme))
        (OUT / f'runner-{name}.svg').write_text(runner(theme, name == 'dark'))
    for name, label, fill, ink in (('android', 'Download for Android', BLAZE, INK),
                                   ('browser', 'Try it in the browser', '#59615B', '#FFFFFF'),
                                   ('iphone', 'iPhone (alpha)', '#59615B', '#FFFFFF')):
        (OUT / f'cta-{name}.svg').write_text(button(label, fill, ink))
    print('times', MINUTES)
