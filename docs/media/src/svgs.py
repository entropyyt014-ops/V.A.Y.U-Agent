"""Writes the README's animated SVGs (hero, flow, metrics, creator) and the film's Aurora art.

v2.4 look: paper, ink and one sunflower, thick ink outlines, flat fills. Aurora comes from
tools/art/aurora.py (the one source of the bot's shapes), so a change there reaches the README too.
Fonts are subset and embedded as base64 WOFF2: GitHub shows SVGs as <img>, which loads no fonts.

    cd docs/media/src && npm i && python3 svgs.py
"""
import base64, importlib.util, io, json, os
from fontTools import subset
from fontTools.ttLib import TTFont

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.dirname(HERE)
ROOT = os.path.abspath(os.path.join(OUT, '..', '..'))
FS = os.path.join(HERE, 'node_modules', '@fontsource')

spec = importlib.util.spec_from_file_location('aurora', os.path.join(ROOT, 'tools', 'art', 'aurora.py'))
aurora = importlib.util.module_from_spec(spec); spec.loader.exec_module(aurora)

PAPER, CARD, INK, MUTED, FAINT, HAIR = '#FAF7F0', '#FFFFFF', '#1A1A1A', '#6E6A62', '#B4AEA2', '#E6E1D6'
SUN, SUN_SOFT, OK, BAD = '#FFD84D', '#FFF3C4', '#2E8B57', '#D93B3B'

TEXT = ''.join(chr(c) for c in range(0x20, 0x7F)) + '·—’“”→←×…−✓•'

def font(pkg, file, family, weight):
    opts = subset.Options(); opts.flavor = 'woff2'; opts.layout_features = ['kern', 'liga']
    f = TTFont(os.path.join(FS, pkg, 'files', file))
    s = subset.Subsetter(opts); s.populate(text=TEXT); s.subset(f)
    buf = io.BytesIO(); f.flavor = 'woff2'; f.save(buf)
    b64 = base64.b64encode(buf.getvalue()).decode()
    return f"@font-face{{font-family:'{family}';font-weight:{weight};src:url(data:font/woff2;base64,{b64}) format('woff2');}}"

F = {
    'sg500': ('space-grotesk', 'space-grotesk-latin-500-normal.woff2', 'SG', 500),
    'sg700': ('space-grotesk', 'space-grotesk-latin-700-normal.woff2', 'SG', 700),
    'in400': ('inter', 'inter-latin-400-normal.woff2', 'IN', 400),
    'in600': ('inter', 'inter-latin-600-normal.woff2', 'IN', 600),
    'mo400': ('jetbrains-mono', 'jetbrains-mono-latin-400-normal.woff2', 'MO', 400),
}
def fonts(*keys): return ''.join(font(*F[k]) for k in keys)

BASE_CSS = '''
.sg{font-family:'SG','Segoe UI',sans-serif}.in{font-family:'IN','Segoe UI',sans-serif}.mono{font-family:'MO',monospace}
.bob{animation:bob 2.6s ease-in-out infinite}
@keyframes bob{50%{transform:translateY(-7px)}}
.blink{transform-box:fill-box;transform-origin:center;animation:blink 4.2s infinite}
@keyframes blink{0%,46%,50%,100%{transform:scaleY(1)}48%{transform:scaleY(.1)}}
.float{animation:float 7s ease-in-out infinite}
@keyframes float{50%{transform:translate(0,-10px) rotate(6deg)}}
.march{stroke-dasharray:7 9;animation:march 1s linear infinite}
@keyframes march{to{stroke-dashoffset:-32}}
@media (prefers-reduced-motion:reduce){*{animation:none!important}}'''

# ------------------------------------------------------------------ Aurora, from the art script

def bot(pose, pid, eyes=True, blink=True):
    """Aurora's markup in its 120 x 120 units. Clip ids get a prefix so several bots share a file."""
    a = aurora.Art(); getattr(aurora, 'pose_' + pose)(a)
    body = ''.join(a.svg).replace('id="c', f'id="{pid}c').replace('url(#c', f'url(#{pid}c')
    if eyes:
        e = aurora.Art(); aurora.eyes_layer(e)
        body += f'<g class="{"blink" if blink else ""}">{"".join(e.svg)}</g>'
    return body

def film_art():
    """window.AURORA for film.html: each pose as an inline <svg>, eyes as their own layer."""
    out = {}
    for pose in ('wave', 'point', 'work', 'logo'):
        out[pose] = f'<svg viewBox="0 0 120 120" width="100%" height="100%" style="overflow:visible">{bot(pose, "f" + pose, eyes=False)}<g class="eyes">{"".join(_eyes())}</g></svg>'
    return 'window.AURORA = ' + json.dumps(out) + ';\n'

def _eyes():
    e = aurora.Art(); aurora.eyes_layer(e); return e.svg

# ------------------------------------------------------------------ shared drawing

def frame(w, h, pid, dots=True):
    """Paper card with an ink outline and a faint dot grid."""
    out = [f'<rect x="3" y="3" width="{w-6}" height="{h-6}" rx="30" fill="{PAPER}" stroke="{INK}" stroke-width="3"/>']
    if dots:
        out.append(f'<rect x="3" y="3" width="{w-6}" height="{h-6}" rx="30" fill="url(#{pid}dots)"/>')
    return '\n'.join(out)

def defs_dots(pid):
    return (f'<pattern id="{pid}dots" width="26" height="26" patternUnits="userSpaceOnUse">'
            f'<circle cx="13" cy="13" r="1.6" fill="{HAIR}"/></pattern>')

def card(x, y, w, h, r=22, fill=CARD, shadow=6, sw=2.6):
    """A flat card: hard ink shadow, then the card with its ink outline."""
    s = f'<rect x="{x+shadow}" y="{y+shadow}" width="{w}" height="{h}" rx="{r}" fill="{INK}"/>' if shadow else ''
    return s + f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{r}" fill="{fill}" stroke="{INK}" stroke-width="{sw}"/>'

def star(x, y, s=1.0, fill=SUN):
    return (f'<path transform="translate({x} {y}) scale({s})" d="M0,-14 L4,-4 L14,0 L4,4 L0,14 L-4,4 L-14,0 L-4,-4 Z" '
            f'fill="{fill}" stroke="{INK}" stroke-width="2.4" stroke-linejoin="round"/>')

def squiggle(x, y, s=1.0):
    return (f'<path transform="translate({x} {y}) scale({s})" d="M0,0 q8,-10 16,0 t16,0 t16,0 t16,0" fill="none" '
            f'stroke="{INK}" stroke-width="2.6" stroke-linecap="round"/>')

def svg(w, h, css, defs, body, title):
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" viewBox="0 0 {w} {h}" role="img" aria-label="{title}">
<title>{title}</title>
<style>{css}</style>
<defs>{defs}</defs>
{body}
</svg>
'''

# ------------------------------------------------------------------ hero

def hero():
    w, h = 1280, 460
    css = fonts('sg500', 'sg700', 'in400', 'mo400') + BASE_CSS + '''
.in1{opacity:0;animation:in .8s cubic-bezier(.2,.9,.3,1.25) forwards}
@keyframes in{from{opacity:0;transform:translateY(16px)}to{opacity:1;transform:none}}
.d1{animation-delay:.1s}.d2{animation-delay:.25s}.d3{animation-delay:.4s}.d4{animation-delay:.55s}.d5{animation-delay:.7s}
.hl{transform-box:fill-box;transform-origin:left center;transform:scaleX(0);animation:hl .7s .35s cubic-bezier(.6,0,.2,1) forwards}
@keyframes hl{to{transform:scaleX(1)}}
.wave{transform-box:fill-box;transform-origin:30% 70%;animation:wave 1.6s ease-in-out infinite}
@keyframes wave{0%,100%{transform:rotate(0)}25%{transform:rotate(-5deg)}75%{transform:rotate(4deg)}}
.chip{animation:pulse 1.8s ease-in-out infinite}@keyframes pulse{50%{opacity:.45}}
'''
    defs = defs_dots('h')
    body = f'''{frame(w, h, 'h')}
<g class="float" style="animation-delay:-2s">{star(1180, 86, 1.1)}</g>
<g class="float" style="animation-delay:-4s">{star(470, 400, .7, CARD)}</g>
<g class="float">{squiggle(1100, 392, .9)}</g>
<circle cx="86" cy="80" r="16" fill="{SUN}" stroke="{INK}" stroke-width="2.6"/>
<ellipse cx="270" cy="398" rx="120" ry="13" fill="{INK}" opacity=".1"/>
<g class="bob"><g class="wave"><g transform="translate(110 80) scale(2.75)">{bot('wave', 'hw')}</g></g></g>
<g class="in1 d1">
  {card(520, 70, 366, 42, 21, SUN_SOFT, 0, 2.2)}
  <circle class="chip" cx="545" cy="91" r="6" fill="{SUN}" stroke="{INK}" stroke-width="1.8"/>
  <text x="562" y="97" class="mono" font-size="15" fill="{INK}" letter-spacing="1">v2.4 · AURORA · ANDROID · MCP</text>
</g>
<g class="in1 d2">
  <rect class="hl" x="512" y="196" width="440" height="50" rx="8" fill="{SUN}"/>
  <text x="516" y="240" class="sg" font-weight="700" font-size="150" letter-spacing="6" fill="{INK}">VAYU</text>
</g>
<text x="520" y="300" class="sg in1 d3" font-weight="500" font-size="38" fill="{INK}">Your AI, with hands on your phone.</text>
<text x="520" y="342" class="in in1 d4" font-size="19" fill="{MUTED}">Claude, ChatGPT or Claude Code reads your screen, then taps, types and scrolls.</text>
<text x="520" y="370" class="in in1 d4" font-size="19" fill="{MUTED}"><tspan fill="{INK}" font-weight="600">Aurora</tspan> runs to every button it presses, so you see each move.</text>
<text x="520" y="412" class="mono in1 d5" font-size="13" fill="{MUTED}" letter-spacing="2.2">SEE · TOUCH · TYPE · MOVE · YOU STAY IN CHARGE</text>'''
    return svg(w, h, css, defs, body, 'VAYU: your AI, with hands on your phone')

# ------------------------------------------------------------------ flow

def icon(kind, x, y):
    g = f'<g transform="translate({x} {y}) scale(1.5)" fill="none" stroke="{INK}" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">'
    return g + {
        'ai': '<path d="M12 3l1.9 5.1L19 10l-5.1 1.9L12 17l-1.9-5.1L5 10l5.1-1.9z"/><path d="M19 16l.8 2.2L22 19l-2.2.8L19 22l-.8-2.2L16 19l2.2-.8z"/>',
        'relay': '<rect x="3" y="4" width="18" height="6" rx="2"/><rect x="3" y="14" width="18" height="6" rx="2"/><path d="M7 7h.01M7 17h.01"/>',
    }[kind] + '</g>'

def flow():
    w, h = 1280, 340
    css = fonts('sg700', 'in400', 'mo400') + BASE_CSS
    defs = defs_dots('f')
    nodes = [(48, 'Your AI', ['Claude · ChatGPT · Claude Code', 'adds one MCP link'], 'ai'),
             (476, 'Your relay', ['free, on your own Render', 'account · one-click deploy'], 'relay'),
             (904, 'VAYU on the phone', ['reads the screen, taps, types', 'Aurora shows every move'], 'bot')]
    body = [frame(w, h, 'f')]
    for x, t, sub, ic in nodes:
        body.append(card(x, 64, 328, 190, 24))
        body.append(f'<rect x="{x+26}" y="88" width="60" height="60" rx="16" fill="{SUN if ic == "bot" else SUN_SOFT}" stroke="{INK}" stroke-width="2.4"/>')
        if ic == 'bot':
            body.append(f'<g transform="translate({x+24.7} {96}) scale(.52)">{bot("logo", "fl", blink=True)}</g>')
        else:
            body.append(icon(ic, x + 38, 100))
        body.append(f'<text x="{x+26}" y="186" class="sg" font-weight="700" font-size="28" fill="{INK}">{t}</text>')
        for j, s in enumerate(sub):
            body.append(f'<text x="{x+26}" y="{214+j*22}" class="in" font-size="16" fill="{MUTED}">{s}</text>')
    for i, (x0, x1, label, sub, d) in enumerate([(376, 476, 'HTTPS · MCP', 'calls →', 1), (804, 904, 'WebSocket', '← dials out', -1)]):
        cx = (x0 + x1) / 2
        body.append(f'<text x="{cx}" y="128" text-anchor="middle" class="mono" font-size="12" fill="{INK}">{label}</text>')
        body.append(f'<text x="{cx}" y="196" text-anchor="middle" class="mono" font-size="11" fill="{MUTED}">{sub}</text>')
        for lane, yy in enumerate((150, 168)):
            body.append(f'<line class="march" x1="{x0+10}" y1="{yy}" x2="{x1-4}" y2="{yy}" stroke="{INK}" stroke-width="2.2" stroke-linecap="round"/>')
            fwd = (d > 0) == (lane == 0)
            a, b = (x0 + 14, x1 - 8) if fwd else (x1 - 8, x0 + 14)
            for k in range(2):
                body.append(f'<circle r="6.5" fill="{SUN if lane == 0 else CARD}" stroke="{INK}" stroke-width="2.2">'
                            f'<animateMotion path="M{a} {yy} L{b} {yy}" dur="1.8s" begin="-{k*0.9 + lane*0.45 + i*0.3:.2f}s" repeatCount="indefinite"/></circle>')
    body.append(f'<text x="640" y="302" text-anchor="middle" class="mono" font-size="14" fill="{INK}" letter-spacing="2">THE PHONE DIALS OUT · NO PUBLIC IP · NO OPEN PORT · YOUR OWN SECRET LINK</text>')
    return svg(w, h, css, defs, '\n'.join(body), 'How VAYU connects: your AI, your relay, your phone')

# ------------------------------------------------------------------ metrics

def metrics():
    w, h = 1280, 320
    css = fonts('sg700', 'in400', 'mo400') + BASE_CSS
    defs = defs_dots('m')
    cards = [('MODEL CALLS · 6 TASKS', '6', '30 calls', '−80%', 6 / 30),
             ('REPLY CHARACTERS', '989', '9,363', '−89%', 989 / 9363),
             ('TOKEN COST · NO CACHE', '58,886', '189,668', '−69%', 58886 / 189668)]
    body = [frame(w, h, 'm')]
    for i, (lab, big, frm, pct, ratio) in enumerate(cards):
        x = 48 + i * 406
        body.append(card(x, 44, 374, 222, 24))
        body.append(f'<text x="{x+26}" y="84" class="mono" font-size="13" fill="{MUTED}" letter-spacing="1.4">{lab}</text>')
        body.append(f'<rect x="{x+282}" y="62" width="68" height="30" rx="15" fill="{SUN}" stroke="{INK}" stroke-width="2.2"/>')
        body.append(f'<text x="{x+316}" y="82" text-anchor="middle" class="mono" font-size="15" fill="{INK}">{pct}</text>')
        body.append(f'<text x="{x+24}" y="168" class="sg" font-weight="700" font-size="70" fill="{INK}" letter-spacing="-1">{big}</text>')
        body.append(f'<text x="{x+26}" y="200" class="mono" font-size="15" fill="{MUTED}">was <tspan text-decoration="line-through">{frm}</tspan></text>')
        bw = 322
        body.append(f'<rect x="{x+26}" y="222" width="{bw}" height="16" rx="8" fill="{CARD}" stroke="{INK}" stroke-width="2.2"/>')
        body.append(f'<rect x="{x+26}" y="222" width="{bw*ratio:.1f}" height="16" rx="8" fill="{SUN}" stroke="{INK}" stroke-width="2.2">'
                    f'<animate attributeName="width" values="{bw};{bw};{bw*ratio:.1f};{bw*ratio:.1f}" keyTimes="0;.12;.4;1" '
                    f'keySplines="0 0 1 1;.6 0 .2 1;0 0 1 1" calcMode="spline" dur="7s" begin="{i*0.25}s" repeatCount="indefinite"/></rect>')
    body.append(f'<text x="640" y="296" text-anchor="middle" class="in" font-size="15" fill="{MUTED}">Same 6 tasks on the same phone: tapping by hand vs. VAYU’s one-call buttons. Details in docs/RESULTS.md</text>')
    return svg(w, h, css, defs, '\n'.join(body), 'Measured: 30 to 6 calls, 9,363 to 989 reply characters, 69% lower token cost')

# ------------------------------------------------------------------ creator

def creator():
    w, h = 1280, 260
    css = fonts('sg500', 'sg700', 'in400', 'mo400') + BASE_CSS + '''
.wave{transform-box:fill-box;transform-origin:30% 70%;animation:wave 1.6s ease-in-out infinite}
@keyframes wave{0%,100%{transform:rotate(0)}25%{transform:rotate(-5deg)}75%{transform:rotate(4deg)}}
.hl{transform-box:fill-box;transform-origin:left center;animation:hl 5s cubic-bezier(.6,0,.2,1) infinite}
@keyframes hl{0%{transform:scaleX(0)}18%,88%{transform:scaleX(1)}100%{transform:scaleX(0)}}
'''
    defs = defs_dots('c')
    yt = f'<rect x="18" y="15" width="30" height="21" rx="6" fill="{INK}"/><path d="M29.5 20.5 L38 25.5 L29.5 30.5 Z" fill="{SUN}"/>'
    ig = (f'<rect x="20" y="13" width="25" height="25" rx="8" fill="none" stroke="{INK}" stroke-width="2.6"/>'
          f'<circle cx="32.5" cy="25.5" r="5.6" fill="none" stroke="{INK}" stroke-width="2.6"/><circle cx="39.5" cy="18.5" r="1.6" fill="{INK}"/>')
    body = f'''{frame(w, h, 'c')}
<g class="float" style="animation-delay:-3s">{star(1220, 56, .8)}</g>
<ellipse cx="148" cy="226" rx="72" ry="9" fill="{INK}" opacity=".1"/>
<g class="bob"><g class="wave"><g transform="translate(58 46) scale(1.5)">{bot('wave', 'cw')}</g></g></g>
<text x="276" y="88" class="mono" font-size="14" fill="{MUTED}" letter-spacing="2.4">DEVELOPED BY</text>
<rect class="hl" x="270" y="118" width="342" height="26" rx="6" fill="{SUN}"/>
<text x="274" y="140" class="sg" font-weight="700" font-size="52" fill="{INK}">Aryan Sharma</text>
<text x="276" y="184" class="in" font-size="20" fill="{MUTED}">Creator of VAYU · <tspan fill="{INK}" font-weight="600">ACE BUILDS</tspan></text>
<g transform="translate(840 64)">{card(0, 0, 370, 52, 26, CARD, 4, 2.4)}{yt}<text x="62" y="32" class="mono" font-size="16" fill="{INK}">youtube.com/@AceBuilds333</text></g>
<g transform="translate(840 140)">{card(0, 0, 370, 52, 26, CARD, 4, 2.4)}{ig}<text x="62" y="32" class="mono" font-size="16" fill="{INK}">instagram.com/acebuilds777</text></g>'''
    return svg(w, h, css, defs, body, 'Developed by Aryan Sharma, ACE BUILDS')

if __name__ == '__main__':
    for name, fn in [('hero', hero), ('flow', flow), ('metrics', metrics), ('creator', creator)]:
        p = os.path.join(OUT, f'{name}.svg')
        open(p, 'w').write(fn())
        print(p, os.path.getsize(p) // 1024, 'KB')
    p = os.path.join(HERE, 'aurora-art.js')
    open(p, 'w').write('// Generated by svgs.py from tools/art/aurora.py: edit the script, not this file.\n' + film_art())
    print(p)
