"""The TVProxy look for every web page: slowly moving red and blue light under
glass panels, the same as the TV, Android and desktop apps.

One stylesheet is added to each HTML page (see ``theme_middleware``), after the
page's own styles, so it wins: it redefines the colour variables the pages use,
draws the light behind everything and turns the panels into glass. The pages
keep their own layout.
"""
from __future__ import annotations

from aiohttp import web

THEME_CSS = r"""
:root{color-scheme:dark;
  --tv-red:#e52521;--tv-blue:#049cd8;--tv-bg:#0d1220;--tv-text:#e6e9f0;--tv-muted:#c3c9d6;--tv-primary:#7fd3ff;
  --tv-glass:rgba(255,255,255,.06);--tv-glass-strong:rgba(255,255,255,.10);--tv-edge:rgba(255,255,255,.12);
  --tv-field:rgba(6,10,22,.55);--tv-active:linear-gradient(135deg,#ef3b2f,#b8141b);--tv-button:linear-gradient(135deg,#1aa7ec,#0670b3);
  /* the variables the pages already use */
  --bg:#0d1220;--panel:rgba(255,255,255,.06);--line:rgba(255,255,255,.12);--text:#e6e9f0;--muted:#c3c9d6;
  --cyan:#7fd3ff;--blue:#049cd8;--red:#ff6b5e;--green:#9be37a;
  --ink:#e6e9f0;--ink-soft:#c3c9d6;--rose:#7fd3ff;--rose-deep:#7fd3ff;--rose-soft:rgba(127,211,255,.16);
  --cream:#0d1220;--cream-soft:#0d1220;--sage:#81c784;--sage-soft:rgba(129,199,132,.16);--line-strong:rgba(255,255,255,.2)}
html{background:#0d1220!important;min-height:100%}
body{background:transparent!important;color:var(--tv-text)}
/* the light: red and blue clouds, blurred once and then only moved */
body::before{content:""!important;position:fixed!important;left:-15vw!important;top:-20vh!important;right:auto!important;bottom:auto!important;inset:auto;
  width:130vw!important;height:140vh!important;z-index:-1!important;pointer-events:none!important;opacity:1!important;
  background:
    radial-gradient(ellipse 40vw 25vw at 24% 30%,rgba(229,37,33,.50),rgba(229,37,33,0) 70%),
    radial-gradient(ellipse 47vw 28vw at 76% 72%,rgba(4,156,216,.55),rgba(4,156,216,0) 70%),
    radial-gradient(ellipse 27vw 17vw at 62% 22%,rgba(4,156,216,.20),rgba(4,156,216,0) 70%),
    radial-gradient(ellipse 25vw 16vw at 36% 80%,rgba(229,37,33,.18),rgba(229,37,33,0) 70%)!important;
  filter:blur(30px);will-change:transform;animation:tv-drift 36s ease-in-out infinite alternate}
/* fine diagonal lines, barely there */
body::after{content:"";position:fixed;inset:0;z-index:-1;pointer-events:none;
  background:repeating-linear-gradient(135deg,rgba(255,255,255,.035) 0 2px,transparent 2px 26px)}
@keyframes tv-drift{0%{transform:translate(0,0) rotate(0)}50%{transform:translate(-7vw,4vh) rotate(3deg)}100%{transform:translate(4vw,-3vh) rotate(-2deg)}}
@media (prefers-reduced-motion:reduce){body::before{animation:none}}
a{color:var(--tv-primary)}

/* glass panels (admin, guide, player, recordings, simple pages) */
table,.login-card,pre.kv,.nav-group,.channel,.rail,.calendar-main,.stage,.empty,article,section,.card,.recording-card,.nav-tabs,
.groups details,.panel-box{background:var(--tv-glass)!important;border-color:var(--tv-edge)!important;
  box-shadow:0 18px 50px rgba(0,0,0,.35)!important;-webkit-backdrop-filter:blur(14px);backdrop-filter:blur(14px)}
.channel-head,.rail-title,.day-heads,th{background:rgba(4,156,216,.16)!important;color:var(--tv-text)!important;border-color:var(--tv-edge)!important}
td{border-color:rgba(255,255,255,.07)!important}
code,pre{background:rgba(6,10,22,.55)!important;color:#d4eeff!important}
input,select,textarea,.search,.tools input,.tools select{background:var(--tv-field)!important;color:var(--tv-text)!important;border-color:var(--tv-edge)!important}
input:focus,select:focus,textarea:focus,.search:focus{outline:0;border-color:var(--tv-primary)!important;box-shadow:0 0 0 4px rgba(127,211,255,.18)!important}
input[readonly]{color:var(--tv-muted)!important}
h1{background:linear-gradient(90deg,#ff6b5e,#7fd3ff);-webkit-background-clip:text;background-clip:text;color:transparent!important;text-shadow:none!important}
h2,.channel-name,.day-head,.rail h2,.groups summary{color:var(--tv-primary)!important}
.muted,small,.time,.desc,.sub,.tz-hint{color:var(--tv-muted)}

/* buttons: glass; the main action blue; danger red */
button,.tools button,.record,.view-toggle,button.ghost,.group{background:var(--tv-glass-strong)!important;color:var(--tv-text)!important;border:1px solid var(--tv-edge)!important}
button:hover,.tools button:hover,.record:hover,.view-toggle:hover,.group:hover{background:rgba(127,211,255,.18)!important;filter:none!important;box-shadow:0 0 0 3px rgba(127,211,255,.12)!important}
button.primary,.save{background:var(--tv-button)!important;color:#fff!important;border-color:transparent!important;box-shadow:0 8px 22px rgba(4,156,216,.35)!important}
button.danger,.del{background:linear-gradient(135deg,#d93a32,#8f1219)!important;color:#fff!important;border-color:transparent!important}
.record:disabled{background:rgba(129,199,132,.18)!important;color:#c9f4bd!important}

/* the selected item: red, as in the apps */
nav.main a.active,.tools button.active,.channel.active,.group.active,.nav-tabs button.active{background:var(--tv-active)!important;color:#fff!important;
  border-color:transparent!important;box-shadow:0 6px 20px rgba(229,37,33,.40)!important}
nav.main a:hover{background:rgba(127,211,255,.16)!important}
.channel:hover:not(.active){background:rgba(127,211,255,.12)!important}
.nav-tabs button{background:transparent!important;border:0!important;color:var(--tv-muted)!important;box-shadow:none!important}
.nav-tabs button.active{color:#fff!important}

/* guide */
.program{border-color:rgba(255,255,255,.08)!important}
.calendar-main .program,.day .program{background:linear-gradient(135deg,rgba(4,156,216,.38),rgba(4,156,216,.18))!important;border-color:rgba(127,211,255,.35)!important}
.program.current{background:rgba(229,37,33,.14)!important;border-left-color:var(--tv-red)!important}
.progress i,.bar i{background:var(--tv-primary)!important}
.day{background:repeating-linear-gradient(to bottom,transparent 0,transparent 71px,rgba(255,255,255,.06) 72px)!important;border-color:rgba(255,255,255,.07)!important}
.thumb{background:linear-gradient(135deg,#049cd8,#0b5c8a)!important}
.eyebrow,.count,.stage:before{color:#ff8a80!important}

/* messages */
.msg{background:rgba(129,199,132,.14)!important;border:1px solid rgba(129,199,132,.45)!important;color:#d8ffd9!important}
.msg.err{background:rgba(229,37,33,.16)!important;border-color:rgba(255,138,128,.5)!important;color:#ffdad6!important}
.pill{background:rgba(127,211,255,.16)}
footer.link{background:linear-gradient(0deg,rgba(13,18,32,.9),rgba(13,18,32,0))!important;color:var(--tv-muted)!important}
.card h2::before{color:#ff6b5e!important}
"""

_TAG = '<style id="tvproxy-theme">' + THEME_CSS + "</style>"


def themed(page: str) -> str:
    """The page with the theme added after its own styles (once)."""
    if 'id="tvproxy-theme"' in page:
        return page
    at = page.find("</head>")
    if at < 0:                       # pages without a <head>: after their last stylesheet
        end = page.rfind("</style>")
        if end < 0:
            return page
        at = end + len("</style>")
    return page[:at] + _TAG + page[at:]


@web.middleware
async def theme_middleware(request: web.Request, handler):
    response = await handler(request)
    if (isinstance(response, web.Response) and response.content_type == "text/html"
            and not request.path.startswith("/api/") and response.body is not None
            and not response.prepared):
        try:
            text = response.text
        except Exception:
            return response
        if text and ("<style" in text or "</head>" in text):
            response.text = themed(text)
    return response
