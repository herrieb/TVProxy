import math
# drupelets of the berry: rows of circles forming a rounded berry shape
cx, cy = 256, 262
dr = []
rows = [(-58, 4, 16.5), (-31, 5, 17.5), (-3, 6, 17.5), (25, 5, 17.5), (52, 5, 16), (77, 4, 14), (98, 2, 11.5)]
for dy, n, r in rows:
    step = r * 1.62                      # overlapping, like a raspberry
    span = (n - 1) * step
    for i in range(n):
        x = cx - span / 2 + i * step
        dr.append((x, cy + dy, r))
circles = "\n".join(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="{r}" fill="url(#drupe)"/><circle cx="{x - r*0.3:.1f}" cy="{y - r*0.34:.1f}" r="{r*0.24:.1f}" fill="#fff" opacity=".5"/>' for x, y, r in dr)

def svg(bg=True):
    back = '''<clipPath id="tile"><rect width="512" height="512" rx="112"/></clipPath>
  <g clip-path="url(#tile)"><rect width="512" height="512" fill="url(#bg)"/>
  <circle cx="150" cy="150" r="190" fill="url(#glowR)"/>
  <circle cx="380" cy="390" r="210" fill="url(#glowB)"/></g>''' if bg else ''
    return f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512" width="512" height="512">
  <defs>
    <linearGradient id="bg" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#141b30"/><stop offset="1" stop-color="#090d18"/></linearGradient>
    <radialGradient id="glowR"><stop offset="0" stop-color="#e52521" stop-opacity=".55"/><stop offset="1" stop-color="#e52521" stop-opacity="0"/></radialGradient>
    <radialGradient id="glowB"><stop offset="0" stop-color="#049cd8" stop-opacity=".6"/><stop offset="1" stop-color="#049cd8" stop-opacity="0"/></radialGradient>
    <linearGradient id="rim" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#ff5a4e"/><stop offset=".5" stop-color="#b98cf0"/><stop offset="1" stop-color="#36b8f0"/></linearGradient>
    <linearGradient id="body" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#232c47"/><stop offset="1" stop-color="#0e1424"/></linearGradient>
    <radialGradient id="screen" cx=".5" cy=".55" r=".75"><stop offset="0" stop-color="#0d4f78"/><stop offset=".55" stop-color="#0b2240"/><stop offset="1" stop-color="#070b16"/></radialGradient>
    <radialGradient id="drupe" cx=".35" cy=".3" r=".8"><stop offset="0" stop-color="#ff6b5e"/><stop offset=".55" stop-color="#e52521"/><stop offset="1" stop-color="#8e0f16"/></radialGradient>
    <linearGradient id="leaf" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#a8e3ff"/><stop offset="1" stop-color="#049cd8"/></linearGradient>
    <linearGradient id="gloss" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#fff" stop-opacity=".16"/><stop offset="1" stop-color="#fff" stop-opacity="0"/></linearGradient>
    <filter id="soft" x="-20%" y="-20%" width="140%" height="140%"><feGaussianBlur stdDeviation="10"/></filter>
    <clipPath id="scr"><rect x="98" y="152" width="316" height="236" rx="38"/></clipPath>
  </defs>
  {back}
  <!-- antennas -->
  <path d="M256 126 L196 64 M256 126 L316 64" stroke="url(#rim)" stroke-width="12" stroke-linecap="round" fill="none"/>
  <circle cx="196" cy="62" r="14" fill="#ff5a4e"/><circle cx="316" cy="62" r="14" fill="#36b8f0"/>
  <!-- feet -->
  <rect x="150" y="414" width="56" height="26" rx="12" fill="#1b2238"/><rect x="306" y="414" width="56" height="26" rx="12" fill="#1b2238"/>
  <!-- glow behind the set -->
  <rect x="74" y="128" width="364" height="290" rx="66" fill="url(#rim)" opacity=".45" filter="url(#soft)"/>
  <!-- the set -->
  <rect x="74" y="128" width="364" height="290" rx="66" fill="url(#body)" stroke="url(#rim)" stroke-width="10"/>
  <rect x="98" y="152" width="316" height="236" rx="38" fill="url(#screen)"/>
  <g clip-path="url(#scr)">
    <circle cx="256" cy="272" r="112" fill="#049cd8" opacity=".28" filter="url(#soft)"/>
    <!-- leaves -->
    <path d="M256 196 C236 170 204 170 190 186 C210 202 236 204 256 196 Z" fill="url(#leaf)"/>
    <path d="M256 196 C276 170 308 170 322 186 C302 202 276 204 256 196 Z" fill="url(#leaf)"/>
    <path d="M256 200 C252 182 256 168 268 158" stroke="#7fd3ff" stroke-width="8" stroke-linecap="round" fill="none"/>
    {circles}
    <!-- scan lines and glass -->
    <rect x="98" y="152" width="316" height="118" fill="url(#gloss)"/>
  </g>
  <rect x="98" y="152" width="316" height="236" rx="38" fill="none" stroke="#ffffff" stroke-opacity=".08" stroke-width="3"/>
</svg>'''
open("berrie-icon.svg", "w").write(svg(True))
open("berrie-mark.svg", "w").write(svg(False))
