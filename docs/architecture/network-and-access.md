# Network topology and access model

How a request reaches the server, and which credential guards which route.
Read this before adding a route: every route must pick one of the credentials below, and the client IP seen by the app is not what it looks like.
Security findings against this model: `docs/security/security-audit-2026-12.md`.

## Request path

```
Internet (viewers abroad, phones, desktop, LG webOS)
    │  HTTPS, tv.berrie.uk
    ▼
Cloudflare  ── TLS terminated here; the only public entry point
    │  Cloudflare Tunnel (outbound from the Pi, no router port forward)
    ▼
cloudflared.service            token: /etc/cloudflared/token (0600 root)
    │  http://127.0.0.1:8080        ⚠ every request now has remote = 127.0.0.1
    ▼
nginx  127.0.0.1:8080  (/etc/nginx/sites-enabled/tv-proxy)
    │  allow 127.0.0.1; deny all;   sets X-Real-IP / X-Forwarded-For = $remote_addr (= 127.0.0.1)
    │  no buffering, 300 s read timeout
    ├─ /media/…                        ─► 127.0.0.1:8090/…   tv-proxy-media  (app.media)
    ├─ /tv/<code>  /tv/<code>/<slug>.ts ─► 127.0.0.1:8090    tv-proxy-media  (short-code playlists)
    └─ /…                              ─► 127.0.0.1:8081    tv-proxy        (app.main)
                                              │
                                              ├─ upstream IPTV provider (HLS/MPEG-TS, one stream at a time)
                                              ├─ EPG sources, TMDB, ESPN, Ollama Cloud, OpenSubtitles
                                              └─ srv01 over Tailscale (recordings sync, builds)

tv-proxy-recorder (app.recorder) ── http://127.0.0.1:8081 (TVPROXY_INTERNAL_URL) ── ffmpeg ── rclone → OneDrive
```

### Ports on the Pi (10 December 2026)

| Port | Bound to | Service | Intended exposure |
|---|---|---|---|
| 22 | `0.0.0.0`, `::` | sshd (key only) | LAN + tailnet |
| 8080 | `127.0.0.1` | nginx | cloudflared only |
| 8081 | **`0.0.0.0`** | tv-proxy (`TVPROXY_LISTEN_HOST`, default `127.0.0.1`) | should be `127.0.0.1` |
| 8090 | `0.0.0.0` | tv-proxy-media (`MEDIA_HOST`, default `0.0.0.0`) | LAN TV + nginx |
| 20241 | `127.0.0.1` | cloudflared metrics | local |
| 6061 | `127.0.0.1` | — | local |

`ufw` is installed but disabled, so whatever binds `0.0.0.0` is reachable from the home LAN and the tailnet, bypassing nginx.

### The client IP

- **Through the tunnel** the app sees `request.remote == 127.0.0.1` and `X-Real-IP: 127.0.0.1`. The real address is only in `CF-Connecting-IP`, which nginx passes through untouched but does not use.
- **Directly on 8081/8090** (LAN, tailnet) `request.remote` is the real peer, but `X-Real-IP` is whatever the client sent.
- Consequence: an IP-based control is only meaningful once nginx sets `real_ip_header CF-Connecting-IP` (with `set_real_ip_from 127.0.0.1`) and the app reads that header **only** when `request.remote` is loopback.
  Until then, per-IP rate limits are one global bucket and `media.py`'s network allowlist (which contains `127.0.0.0/8`) admits all tunnel traffic.

## Credentials

| Credential | Format / storage | Sent as | Guards | Checked in |
|---|---|---|---|---|
| Admin session | HMAC-signed cookie `tv_session`, key file 0600, includes the password hash; 7 days; `HttpOnly`, `SameSite=Strict` | cookie | `/admin/*` | `admin.py` `admin_auth_middleware` (+ `csrf_middleware` on POST) |
| Admin password | bcrypt | form login, or HTTP Basic | `/admin/*` (Basic as a fallback) | `admin.py` `_authenticate` |
| API token | 256-bit, SHA-256 hashed, expiry + disable | `Authorization: Bearer` | `/api/v1/*` (management API) | `api.py` `api_auth_middleware` |
| Device token | 256-bit, SHA-256 hashed, per device, revocable | `Authorization: Bearer` | `/api/app/v1/*` (Android, desktop, webOS) | `app_api.py` |
| Signed media link | HMAC over path + device, 6 h | `/api/app/v1/…?sig=` | one media path for one device (players that cannot send headers) | `app_api.py` `_signed_device_id` |
| Image / Cast signature | HMAC of the URL | path segment `/img/<sig>`, `/cg/<sig>/…` | image proxy, Chromecast files | `app_api.py` `_img_sig`, `gcast.check` |
| Viewer token | `token_urlsafe(32)`, **plaintext** in `viewers.token`; optional `expires_at`, `allowed_channel_ids` | `?token=` (and path of `/rec/{token}`) | classic viewer routes: `/live/*.m3u8`, `/proxy`, `/playlist.m3u`, `/guide*`, `/player`, `/record`, `/recordings*`, `/movie*` | each handler calls `viewers.get_by_token()` itself |
| Short code | 4 characters (`token_urlsafe(3)[:4]`, migrated ones 4 hex) | path `/tv/{code}` | short playlist URL for the LG's SS IPTV | `streaming.py`, `media.py` route `merged` |
| `MEDIA_TOKEN` | one shared secret | path segment | media server routes other than `merged`, `ts`, `icons`, `/health` | `media.py` `guard` |
| Adult unlock | 4-digit PIN (bcrypt) → 12 h unlock key | header | `/api/app/v1/adult/*` | `app_api.py` `_adult_unlocked` |
| Parent PIN | salted, 5 tries / 10 min | body | leaving a kids profile, family settings | `family.py` |

### Rules for a new route

1. **Under `/api/app/v1`** you get the device token for free from the middleware; you still have to check *what* the device may do: ownership (`_who(request)`), manager role (`_is_manager`), adult unlock, kids profile.
2. **A classic viewer route** must call the shared viewer check and honour `disabled`, `expires_at` **and** `allowed_channel_ids`. The current handlers do this one by one, and several forget `expires_at` (audit S19).
3. **Never accept a URL from the client and fetch it.** Issue it yourself and sign it (as `_img_sig` does), then verify the signature. `/proxy` is the counter-example (audit S4).
4. **Anything that fetches** a URL from the provider, EPG or a user must pass the SSRF check (`security.validate_upstream_url_runtime`) on every redirect hop, with a size cap and a timeout.
5. **Anything that starts ffmpeg/ffprobe** uses `create_subprocess_exec` with an argv list, `-protocol_whitelist` when the input is a URL, and a global concurrency limit.
6. **Do not put long-lived tokens into URLs** that end up in playlists, logs or `Referer`. Prefer a signed, short-lived link.
