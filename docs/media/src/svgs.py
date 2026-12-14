"""Writes the animated SVGs for the README (hero, flow, metrics, creator).

Fonts are subset and embedded as base64 WOFF2, because GitHub shows SVGs as <img>, which
cannot load outside fonts. Run from this folder after `npm i`:  python3 svgs.py
"""
import base64, io, math, os
from fontTools import subset
from fontTools.ttLib import TTFont

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.dirname(HERE)
FS = os.path.join(HERE, 'node_modules', '@fontsource')

TEXT = ''.join(chr(c) for c in range(0x20, 0x7F)) + '·—’→×…−✓'

def font(pkg, file, family, weight):
    opts = subset.Options(); opts.flavor = 'woff2'; opts.layout_features = ['kern', 'liga']
    f = TTFont(os.path.join(FS, pkg, 'files', file))
    s = subset.Subsetter(opts); s.populate(text=TEXT); s.subset(f)
    buf = io.BytesIO(); f.flavor = 'woff2'; f.save(buf)
    b64 = base64.b64encode(buf.getvalue()).decode()
    return f"@font-face{{font-family:'{family}';font-weight:{weight};src:url(data:font/woff2;base64,{b64}) format('woff2');}}"

F = {
    'sg500': lambda: font('space-grotesk', 'space-grotesk-latin-500-normal.woff2', 'SG', 500),
    'sg700': lambda: font('space-grotesk', 'space-grotesk-latin-700-normal.woff2', 'SG', 700),
    'in400': lambda: font('inter', 'inter-latin-400-normal.woff2', 'IN', 400),
    'in600': lambda: font('inter', 'inter-latin-600-normal.woff2', 'IN', 600),
    'mo400': lambda: font('jetbrains-mono', 'jetbrains-mono-latin-400-normal.woff2', 'MO', 400),
}
def fonts(*keys): return ''.join(F[k]() for k in keys)

CYAN, VIOLET, ROSE, AMBER, MINT, INK, MIST = '#46E1FF', '#8C7CFF', '#FF6FB5', '#FFC35C', '#4CF0B0', '#F4F6FF', '#AEB6DA'
ARROW = 'M40,30 L40,74 L51.5,64 L58.8,80.5 L66,77.3 L58.9,61.3 L73,61.3 Z'

def air_defs(w, h, pre):
    return f'''
  <linearGradient id="{pre}bg" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#0A1030"/><stop offset="1" stop-color="#03040D"/></linearGradient>
  <radialGradient id="{pre}c1"><stop offset="0" stop-color="{CYAN}" stop-opacity=".55"/><stop offset=".5" stop-color="{CYAN}" stop-opacity=".18"/><stop offset="1" stop-color="{CYAN}" stop-opacity="0"/></radialGradient>
  <radialGradient id="{pre}c2"><stop offset="0" stop-color="{VIOLET}" stop-opacity=".5"/><stop offset=".5" stop-color="{VIOLET}" stop-opacity=".17"/><stop offset="1" stop-color="{VIOLET}" stop-opacity="0"/></radialGradient>
  <radialGradient id="{pre}c3"><stop offset="0" stop-color="{ROSE}" stop-opacity=".42"/><stop offset=".5" stop-color="{ROSE}" stop-opacity=".14"/><stop offset="1" stop-color="{ROSE}" stop-opacity="0"/></radialGradient>
  <clipPath id="{pre}clip"><rect width="{w}" height="{h}" rx="26"/></clipPath>'''

def air(w, h, pre, lines=11):
    """The app's background: dusk gradient, three slanted aurora curtains, wind streamlines."""
    out = [f'<rect width="{w}" height="{h}" fill="url(#{pre}bg)"/>',
           f'<g class="cur a"><ellipse cx="{w*.16:.0f}" cy="{h*.12:.0f}" rx="{w*.36:.0f}" ry="{w*.6:.0f}" fill="url(#{pre}c1)" transform="rotate(-62 {w*.16:.0f} {h*.12:.0f})"/></g>',
           f'<g class="cur b"><ellipse cx="{w*.9:.0f}" cy="{h*.5:.0f}" rx="{w*.36:.0f}" ry="{w*.55:.0f}" fill="url(#{pre}c2)" transform="rotate(-62 {w*.9:.0f} {h*.5:.0f})"/></g>',
           f'<g class="cur c"><ellipse cx="{w*.36:.0f}" cy="{h*1.05:.0f}" rx="{w*.38:.0f}" ry="{w*.5:.0f}" fill="url(#{pre}c3)" transform="rotate(-62 {w*.36:.0f} {h*1.05:.0f})"/></g>']
    for i in range(lines):
        y0 = h * (i - 3) / (lines - 3) - h * .15
        amp = h * (.03 + .015 * (i % 3)); ln = w * (.55 + .08 * (i % 4))
        pts = []
        for s in range(0, 61):
            x = -.05 * w + 1.1 * w * s / 60
            y = y0 + x * .16 + amp * math.sin(2 * math.pi * x / ln + i * .9)
            pts.append(f'{x:.1f},{y:.1f}')
        tint = ['#ffffff', CYAN, VIOLET][i % 3]
        out.append(f'<polyline points="{" ".join(pts)}" fill="none" stroke="{tint}" stroke-opacity=".10" stroke-width="1.2"/>')
        out.append(f'<polyline class="gust" style="animation-delay:-{(i*1.37)%9:.2f}s;animation-duration:{7+(i%4)*1.5:.1f}s" points="{" ".join(pts)}" fill="none" stroke="{tint}" stroke-opacity=".38" stroke-width="1.5" stroke-linecap="round" stroke-dasharray="90 1600"/>')
    return '\n  '.join(out)

AIR_CSS = '''
.cur{transform-box:view-box;animation:drift 16s ease-in-out infinite alternate}
.cur.b{animation-duration:19s;animation-delay:-6s}.cur.c{animation-duration:22s;animation-delay:-11s}
@keyframes drift{0%{transform:translate(-3%,0)}100%{transform:translate(4%,2%)}}
.gust{animation:gust 8s linear infinite}
@keyframes gust{from{stroke-dashoffset:1690}to{stroke-dashoffset:0}}
@media (prefers-reduced-motion:reduce){*{animation:none!important}}'''

def glass(x, y, w, h, r=22, extra=''):
    return (f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{r}" fill="#070B22" fill-opacity=".62"/>'
            f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{r}" fill="url(#glassF)" stroke="url(#glassS)" stroke-width="1.2" {extra}/>'
            f'<rect x="{x+1}" y="{y+1}" width="{w-2}" height="{h*.5:.0f}" rx="{r-1}" fill="url(#sheen)"/>')

GLASS_DEFS = '''
  <linearGradient id="glassF" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#fff" stop-opacity=".10"/><stop offset="1" stop-color="#fff" stop-opacity=".035"/></linearGradient>
  <linearGradient id="glassS" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#fff" stop-opacity=".34"/><stop offset="1" stop-color="#fff" stop-opacity=".08"/></linearGradient>
  <linearGradient id="sheen" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#fff" stop-opacity=".07"/><stop offset="1" stop-color="#fff" stop-opacity="0"/></linearGradient>'''

def pointer_defs():
    return f'''
  <linearGradient id="pg" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="{CYAN}"/><stop offset=".55" stop-color="{VIOLET}"/><stop offset="1" stop-color="{ROSE}"/></linearGradient>
  <filter id="pglow" x="-80%" y="-80%" width="260%" height="260%"><feGaussianBlur stdDeviation="3"/></filter>
  <g id="arrow" transform="translate(-40 -30)"><path d="{ARROW}" fill="{VIOLET}" opacity=".9" filter="url(#pglow)"/><path d="{ARROW}" fill="url(#pg)" stroke="#fff" stroke-width="2" stroke-linejoin="round"/></g>'''

def svg(w, h, css, defs, body, title):
    return f'''<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="{w}" height="{h}" viewBox="0 0 {w} {h}" role="img" aria-label="{title}">
<title>{title}</title>
<style>{css}</style>
<defs>{defs}
</defs>
{body}
</svg>
'''

# ------------------------------------------------------------------ hero
def hero():
    w, h = 1280, 460
    css = fonts('sg500', 'sg700', 'in400', 'mo400') + AIR_CSS + f'''
.mono{{font-family:'MO',monospace}} .sg{{font-family:'SG','Segoe UI',sans-serif}} .in{{font-family:'IN','Segoe UI',sans-serif}}
.rise{{opacity:0;animation:rise 1.1s cubic-bezier(.2,.8,.2,1) forwards}}
@keyframes rise{{from{{opacity:0;transform:translateY(18px)}}to{{opacity:1;transform:none}}}}
.l1{{animation-delay:.15s}}.l2{{animation-delay:.3s}}.l3{{animation-delay:.45s}}.l4{{animation-delay:.6s}}.l5{{animation-delay:.75s}}
.dot{{animation:pulse 1.6s ease-in-out infinite}}
@keyframes pulse{{50%{{opacity:.35}}}}
'''
    defs = air_defs(w, h, 'h') + GLASS_DEFS + pointer_defs() + f'''
  <linearGradient id="wg" gradientUnits="userSpaceOnUse" x1="0" y1="0" x2="1280" y2="0" spreadMethod="reflect">
    <stop offset="0" stop-color="{CYAN}"/><stop offset=".3" stop-color="{VIOLET}"/><stop offset=".6" stop-color="{ROSE}"/><stop offset=".85" stop-color="{AMBER}"/><stop offset="1" stop-color="{CYAN}"/>
    <animateTransform attributeName="gradientTransform" type="translate" values="-640 0;0 0;-640 0" dur="12s" repeatCount="indefinite"/>
  </linearGradient>
  <filter id="soft" x="-20%" y="-50%" width="140%" height="200%"><feGaussianBlur stdDeviation="22"/></filter>'''
    # pointer: glides in, taps near the tagline, glides out (7 s loop)
    tap = (872, 294)
    motion = f'M 1180 470 C 1080 420, 960 360, {tap[0]} {tap[1]} C 960 350, 1060 420, 1150 480'
    body = f'''<g clip-path="url(#hclip)">
  {air(w, h, 'h')}
  <g class="rise l1">
    {glass(475, 52, 330, 40, 20)}
    <circle class="dot" cx="499" cy="72" r="5" fill="{MINT}"/>
    <text x="514" y="78" class="mono" font-size="15" fill="{INK}" letter-spacing="1.2">v2.3.0 · ANDROID · MCP · OSS</text>
  </g>
  <g class="rise l2">
    <text x="640" y="238" text-anchor="middle" class="sg" font-weight="700" font-size="168" letter-spacing="14" fill="url(#wg)" opacity=".45" filter="url(#soft)">VAYU</text>
    <text x="640" y="238" text-anchor="middle" class="sg" font-weight="700" font-size="168" letter-spacing="14" fill="url(#wg)">VAYU</text>
  </g>
  <text x="640" y="306" text-anchor="middle" class="sg rise l3" font-weight="500" font-size="36" fill="{INK}">Your phone, as your <tspan fill="{CYAN}">AI’s computer</tspan>.</text>
  <text x="640" y="352" text-anchor="middle" class="in rise l4" font-size="19" fill="{MIST}">Claude, ChatGPT or Claude Code reads the screen, taps, types and scrolls, and you see every move.</text>
  <text x="640" y="404" text-anchor="middle" class="mono rise l5" font-size="14" fill="{MIST}" opacity=".75" letter-spacing="2">SEE · TOUCH · TYPE · MOVE · YOU STAY IN CHARGE</text>
  <g>
    <circle cx="{tap[0]}" cy="{tap[1]}" r="10" fill="none" stroke="{CYAN}" stroke-width="2.5" opacity="0">
      <animate attributeName="r" values="10;10;80;80" keyTimes="0;.42;.62;1" dur="7s" repeatCount="indefinite"/>
      <animate attributeName="opacity" values="0;0;.95;0;0" keyTimes="0;.419;.42;.62;1" dur="7s" repeatCount="indefinite"/>
    </circle>
    <circle cx="{tap[0]}" cy="{tap[1]}" r="10" fill="none" stroke="{VIOLET}" stroke-width="2" opacity="0">
      <animate attributeName="r" values="10;10;52;52" keyTimes="0;.44;.6;1" dur="7s" repeatCount="indefinite"/>
      <animate attributeName="opacity" values="0;0;.9;0;0" keyTimes="0;.439;.44;.6;1" dur="7s" repeatCount="indefinite"/>
    </circle>
    <g opacity="0">
      <animate attributeName="opacity" values="0;0;1;1;0;0" keyTimes="0;.06;.14;.68;.8;1" dur="7s" repeatCount="indefinite"/>
      <animateMotion path="{motion}" keyPoints="0;0;.5;.5;1;1" keyTimes="0;.06;.4;.5;.8;1" calcMode="spline" keySplines="0 0 1 1;.4 0 .2 1;0 0 1 1;.5 0 .7 1;0 0 1 1" dur="7s" repeatCount="indefinite"/>
      <g><animateTransform attributeName="transform" type="scale" values="1;1;.84;1;1" keyTimes="0;.4;.43;.47;1" dur="7s" repeatCount="indefinite"/><use href="#arrow" xlink:href="#arrow"/></g>
    </g>
  </g>
</g>
<rect x=".6" y=".6" width="{w-1.2}" height="{h-1.2}" rx="26" fill="none" stroke="#fff" stroke-opacity=".12"/>'''
    return svg(w, h, css, defs, body, 'VAYU: your phone, as your AI’s computer')

# ------------------------------------------------------------------ flow
def icon_ai(x, y):
    return f'<g transform="translate({x} {y}) scale(1.6)" fill="none" stroke="{INK}" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M12 3l1.9 5.1L19 10l-5.1 1.9L12 17l-1.9-5.1L5 10l5.1-1.9z"/><path d="M19 16l.8 2.2L22 19l-2.2.8L19 22l-.8-2.2L16 19l2.2-.8z"/></g>'
def icon_relay(x, y):
    return f'<g transform="translate({x} {y}) scale(1.6)" fill="none" stroke="{INK}" stroke-width="1.7" stroke-linecap="round"><rect x="3" y="4" width="18" height="6" rx="2"/><rect x="3" y="14" width="18" height="6" rx="2"/><path d="M7 7h.01M7 17h.01"/></g>'
def icon_phone(x, y):
    return f'<g transform="translate({x} {y}) scale(1.6)" fill="none" stroke="{INK}" stroke-width="1.7" stroke-linecap="round"><rect x="6" y="2.5" width="12" height="19" rx="3"/><path d="M11 18.5h2"/></g>'

def flow():
    w, h = 1280, 330
    css = fonts('sg500', 'in400', 'mo400') + AIR_CSS + '''
.sg{font-family:'SG','Segoe UI',sans-serif}.in{font-family:'IN','Segoe UI',sans-serif}.mono{font-family:'MO',monospace}
.wire{stroke-dasharray:6 8;animation:march 1.2s linear infinite}
@keyframes march{to{stroke-dashoffset:-28}}
.halo{animation:halo 2.4s ease-in-out infinite}
@keyframes halo{50%{opacity:.35}}
'''
    defs = air_defs(w, h, 'f') + GLASS_DEFS + f'''
  <linearGradient id="i1" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="{CYAN}" stop-opacity=".45"/><stop offset="1" stop-color="{VIOLET}" stop-opacity=".45"/></linearGradient>
  <linearGradient id="i2" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="{VIOLET}" stop-opacity=".5"/><stop offset="1" stop-color="{ROSE}" stop-opacity=".45"/></linearGradient>
  <linearGradient id="i3" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="{ROSE}" stop-opacity=".48"/><stop offset="1" stop-color="{AMBER}" stop-opacity=".45"/></linearGradient>
  <radialGradient id="pk"><stop offset="0" stop-color="#fff"/><stop offset=".25" stop-color="#fff" stop-opacity=".9"/><stop offset="1" stop-color="#fff" stop-opacity="0"/></radialGradient>'''
    nodes = [(40, 'Your AI', ['Claude · ChatGPT · Claude Code', 'one MCP link, as a connector'], 'i1', icon_ai),
             (475, 'Your relay', ['Node, on your own Render', 'account · free · one click'], 'i2', icon_relay),
             (910, 'VAYU on the phone', ['Accessibility service + overlay', 'pointer · pill · kill switch'], 'i3', icon_phone)]
    body = [f'<g clip-path="url(#fclip)">', air(w, h, 'f', 9)]
    for x, t, sub, ig, ic in nodes:
        body.append(glass(x, 70, 330, 180, 24))
        body.append(f'<rect x="{x+28}" y="98" width="56" height="56" rx="16" fill="url(#{ig})" stroke="#fff" stroke-opacity=".25"/>')
        body.append(ic(x + 36.8, 106.8))
        body.append(f'<text x="{x+28}" y="192" class="sg" font-weight="500" font-size="27" fill="{INK}">{t}</text>')
        for j, s in enumerate(sub):
            body.append(f'<text x="{x+28}" y="{220+j*22}" class="in" font-size="16" fill="{MIST}">{s}</text>')
    # wires: request toward the relay on the top lane, reply back on the bottom lane
    wires = [(370, 475, CYAN, VIOLET, 'HTTPS · MCP', 1), (805, 910, ROSE, VIOLET, 'WebSocket', -1)]
    for i, (x0, x1, ca, cb, label, d) in enumerate(wires):
        body.append(f'<text x="{(x0+x1)/2}" y="128" text-anchor="middle" class="mono" font-size="12" fill="{MIST}" letter-spacing="1">{label}</text>')
        body.append(f'<text x="{(x0+x1)/2}" y="196" text-anchor="middle" class="mono" font-size="11" fill="{MIST}" opacity=".7">{"→ calls" if d>0 else "← dials out"}</text>')
        for lane, (yy, col, rev) in enumerate([(150, ca, False), (166, cb, True)]):
            body.append(f'<line class="wire" x1="{x0+4}" y1="{yy}" x2="{x1-4}" y2="{yy}" stroke="{col}" stroke-opacity=".55" stroke-width="2"/>')
            fwd = (d > 0) != rev
            a, b = (x0 + 8, x1 - 8) if fwd else (x1 - 8, x0 + 8)
            for k in range(2):
                body.append(f'<g><circle r="13" fill="{col}" opacity=".45"/><circle r="5" fill="url(#pk)"/>'
                            f'<animateMotion path="M{a} {yy} L{b} {yy}" dur="1.6s" begin="-{(k*0.8 + lane*0.4 + i*0.25):.2f}s" repeatCount="indefinite"/></g>')
    body.append(f'<text x="640" y="296" text-anchor="middle" class="mono" font-size="14" fill="{MIST}" letter-spacing="2">THE PHONE DIALS OUT · NO PUBLIC IP · NO OPEN PORT · YOUR OWN SECRET LINK</text>')
    body.append('</g>')
    body.append(f'<rect x=".6" y=".6" width="{w-1.2}" height="{h-1.2}" rx="26" fill="none" stroke="#fff" stroke-opacity=".12"/>')
    return svg(w, h, css, defs, '\n'.join(body), 'How VAYU connects: your AI, your relay, your phone')

# ------------------------------------------------------------------ metrics
def metrics():
    w, h = 1280, 300
    css = fonts('sg700', 'in400', 'mo400') + AIR_CSS + '''
.sg{font-family:'SG','Segoe UI',sans-serif}.in{font-family:'IN','Segoe UI',sans-serif}.mono{font-family:'MO',monospace}
'''
    defs = air_defs(w, h, 'm') + GLASS_DEFS + f'''
  <linearGradient id="bar" x1="0" y1="0" x2="1" y2="0"><stop offset="0" stop-color="{CYAN}"/><stop offset=".55" stop-color="{VIOLET}"/><stop offset="1" stop-color="{ROSE}"/></linearGradient>
  <linearGradient id="num" x1="0" y1="0" x2="1" y2="0"><stop offset="0" stop-color="{CYAN}"/><stop offset="1" stop-color="{VIOLET}"/></linearGradient>'''
    cards = [('MODEL CALLS · 6 TASKS', '6', '30 calls', '−80%', 6 / 30),
             ('REPLY CHARACTERS', '989', '9,363', '−89%', 989 / 9363),
             ('TOKEN COST · NO CACHE', '58,886', '189,668', '−69%', 58886 / 189668)]
    body = [f'<g clip-path="url(#mclip)">', air(w, h, 'm', 9)]
    for i, (lab, big, frm, pct, ratio) in enumerate(cards):
        x = 40 + i * 410
        body.append(glass(x, 40, 380, 220, 24))
        body.append(f'<text x="{x+28}" y="82" class="mono" font-size="13" fill="{MIST}" letter-spacing="1.5">{lab}</text>')
        body.append(f'<rect x="{x+292}" y="62" width="64" height="28" rx="14" fill="{MINT}" fill-opacity=".13" stroke="{MINT}" stroke-opacity=".45"/>')
        body.append(f'<text x="{x+324}" y="81" text-anchor="middle" class="mono" font-size="14" fill="{MINT}">{pct}</text>')
        body.append(f'<text x="{x+26}" y="166" class="sg" font-weight="700" font-size="68" fill="url(#num)" letter-spacing="-1">{big}</text>')
        body.append(f'<text x="{x+28}" y="198" class="mono" font-size="15" fill="#7d86b5">was <tspan text-decoration="line-through">{frm}</tspan></text>')
        bw = 324
        body.append(f'<rect x="{x+28}" y="220" width="{bw}" height="8" rx="4" fill="#fff" fill-opacity=".08"/>')
        body.append(f'<rect x="{x+28}" y="220" width="{bw*ratio:.1f}" height="8" rx="4" fill="url(#bar)">'
                    f'<animate attributeName="width" values="{bw};{bw};{bw*ratio:.1f};{bw*ratio:.1f}" keyTimes="0;.12;.4;1" keySplines="0 0 1 1;.2 .8 .2 1;0 0 1 1" calcMode="spline" dur="7s" begin="{i*0.25}s" repeatCount="indefinite"/></rect>')
    body.append('</g>')
    body.append(f'<rect x=".6" y=".6" width="{w-1.2}" height="{h-1.2}" rx="26" fill="none" stroke="#fff" stroke-opacity=".12"/>')
    return svg(w, h, css, defs, '\n'.join(body), 'Measured: 30 to 6 calls, 9,363 to 989 reply characters, 69% lower token cost')

# ------------------------------------------------------------------ creator
def creator():
    w, h = 1280, 250
    css = fonts('sg500', 'sg700', 'in400', 'mo400') + AIR_CSS + '''
.sg{font-family:'SG','Segoe UI',sans-serif}.in{font-family:'IN','Segoe UI',sans-serif}.mono{font-family:'MO',monospace}
.ring{transform-box:fill-box;transform-origin:center;animation:spin 8s linear infinite}
@keyframes spin{to{transform:rotate(360deg)}}
'''
    defs = air_defs(w, h, 'c') + GLASS_DEFS + f'''
  <linearGradient id="rim" gradientUnits="userSpaceOnUse" x1="0" y1="0" x2="1280" y2="0">
    <stop offset="0" stop-color="{CYAN}"/><stop offset=".33" stop-color="{VIOLET}"/><stop offset=".66" stop-color="{ROSE}"/><stop offset="1" stop-color="{AMBER}"/>
    <animateTransform attributeName="gradientTransform" type="rotate" values="0 640 125;360 640 125" dur="10s" repeatCount="indefinite"/>
  </linearGradient>
  <linearGradient id="av" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="{CYAN}"/><stop offset=".5" stop-color="{VIOLET}"/><stop offset="1" stop-color="{ROSE}"/></linearGradient>
  <linearGradient id="avr" x1="0" y1="0" x2="1" y2="0"><stop offset="0" stop-color="{CYAN}"/><stop offset=".5" stop-color="{ROSE}" stop-opacity=".2"/><stop offset="1" stop-color="{VIOLET}"/></linearGradient>'''
    body = f'''<g clip-path="url(#cclip)">
  {air(w, h, 'c', 9)}
  <circle cx="150" cy="125" r="66" fill="url(#av)"/>
  <circle cx="150" cy="125" r="78" fill="none" stroke="url(#avr)" stroke-width="3" stroke-dasharray="160 60 40 60" class="ring"/>
  <text x="150" y="144" text-anchor="middle" class="sg" font-weight="700" font-size="52" fill="#05061a">AS</text>
  <text x="262" y="92" class="mono" font-size="14" fill="{MIST}" letter-spacing="2.5">BUILT BY</text>
  <text x="260" y="146" class="sg" font-weight="700" font-size="50" fill="{INK}">Aryan Sharma</text>
  <text x="262" y="186" class="in" font-size="20" fill="{MIST}">Creator of VAYU · <tspan fill="{INK}">ACE BUILDS</tspan></text>
  <g transform="translate(860 70)">
    {glass(0, 0, 360, 48, 24)}
    <rect x="16" y="14" width="28" height="20" rx="6" fill="#FF3D57"/><path d="M27 19 L35 24 L27 29 Z" fill="#fff"/>
    <text x="58" y="30" class="mono" font-size="16" fill="{INK}">youtube.com/@acebuilds333</text>
  </g>
  <g transform="translate(860 132)">
    {glass(0, 0, 360, 48, 24)}
    <rect x="17" y="13" width="22" height="22" rx="7" fill="none" stroke="url(#av)" stroke-width="2.6"/><circle cx="28" cy="24" r="5" fill="none" stroke="url(#av)" stroke-width="2.6"/>
    <text x="58" y="30" class="mono" font-size="16" fill="{INK}">instagram.com/acebuilds777</text>
  </g>
</g>
<rect x="1.2" y="1.2" width="{w-2.4}" height="{h-2.4}" rx="26" fill="none" stroke="url(#rim)" stroke-width="2.4" stroke-opacity=".85"/>'''
    return svg(w, h, css, defs, body, 'Built by Aryan Sharma, ACE BUILDS')

if __name__ == '__main__':
    for name, fn in [('hero', hero), ('flow', flow), ('metrics', metrics), ('creator', creator)]:
        p = os.path.join(OUT, f'{name}.svg')
        open(p, 'w').write(fn())
        print(p, os.path.getsize(p) // 1024, 'KB')
