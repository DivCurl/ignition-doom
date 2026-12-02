# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# The module behind a real reverse proxy: nginx (doom-test-nginx, host port 18135) in front of
# doom-test-proxy (18134), on the network doom-test-proxynet with two client containers
# (doom-test-client1 .21, client2 .22). For each nginx variant, with the proxy trusted and not:
# the address the gateway sees, forged X-Forwarded-For and X-Forwarded-Host, same-origin POSTs,
# the WebSocket's handshake, and a real game in headless Chrome (Drive.java) started from the start
# page through nginx; then the play password's lockouts per client. Prints a line per check.
#
# Setup (Git Bash, from the repository; MSYS_NO_PATHCONV=1 for the docker commands):
#   docker network create --subnet 172.31.254.0/24 doom-test-proxynet
#   scripts/setup-ignition-container.sh doom-test-proxy --port 18134 -y
#   docker network connect --ip 172.31.254.5 doom-test-proxynet doom-test-proxy
#   docker run -d --name doom-test-nginx --network doom-test-proxynet --ip 172.31.254.10 -p 18135:80 nginx:1.27.5-alpine
#   for i in 1 2; do docker run -d --name doom-test-client$i --network doom-test-proxynet \
#     --ip 172.31.254.2$i python:3.13-alpine sleep infinity; docker cp spike/proxy/pc.py doom-test-client$i:/pc.py; done
# Usage: python spike/proxy/proxytest.py [VARIANT...] [--no-lockouts] [--no-browser]   (lockouts hold 5 minutes)
# Afterwards: docker rm -f doom-test-nginx doom-test-client1 doom-test-client2 doom-test-proxy;
# docker network rm doom-test-proxynet
import json, os, re, secrets, subprocess, sys, tempfile, time, uuid

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import pc  # noqa: E402

ADMIN_PW = "proxy-test-pw"
PLAY_PW = "play-proxy-123"
NGINX_IP, C1, C2 = "172.31.254.10", "172.31.254.21", "172.31.254.22"
HG = "http://127.0.0.1:18134/system/doom/"      # the host, straight to the gateway
HN = "http://127.0.0.1:18135/system/doom/"      # the host, through nginx
CN = "http://doom-test-nginx/system/doom/"      # a client container, through nginx (port 80)
CG = "http://doom-test-proxy:8088/system/doom/"  # a client container, straight to the gateway
ORIGIN_HN, ORIGIN_CN = "http://127.0.0.1:18135", "http://doom-test-nginx"
SHOTS = os.environ.get("PROXY_SHOTS", os.path.join(HERE, "shots"))
VARIANTS = {
    "default": "",
    "xfh": "        proxy_set_header X-Forwarded-Host $host;",
    "host": "        proxy_set_header Host $host;",
    "http_host": "        proxy_set_header Host $http_host;",
    "host_xfh": "        proxy_set_header Host $host;\n        proxy_set_header X-Forwarded-Host $http_host;",
    "recommended": "        proxy_set_header Host $http_host;\n        proxy_set_header X-Forwarded-Host $http_host;",
}
# Same-origin requests that should pass, by (variant, trusted): on port 18135 (the host) and on
# port 80 (a client container). nginx's default sends its upstream's name as Host; $host drops the port.
PASSES = {
    ("default", False): (False, False), ("default", True): (False, False),
    ("xfh", False): (False, False), ("xfh", True): (True, True),
    ("host", False): (False, True), ("host", True): (True, True),
    ("http_host", False): (True, True), ("http_host", True): (True, True),
    ("host_xfh", False): (False, True), ("host_xfh", True): (True, True),
    ("recommended", False): (True, True), ("recommended", True): (True, True),
}
results = []
fails = 0


def env():
    return dict(os.environ, MSYS_NO_PATHCONV="1")


def run(where, reqs):
    if where == "host":
        return [pc.one(r) for r in reqs]
    out = subprocess.run(["docker", "exec", where, "python", "-I", "/pc.py", json.dumps(reqs)],
                         capture_output=True, text=True, env=env())
    if out.returncode != 0:
        raise RuntimeError(out.stderr)
    return json.loads(out.stdout)


def req(where, m, u, h=None, d=None):
    return run(where, [{"m": m, "u": u, "h": h or {}, "d": d}])[0]


def record(variant, trust, what, got, want):
    global fails
    ok = want is None or got == want
    if not ok:
        fails += 1
    results.append((variant, trust, what, got, want, ok))
    print("%-4s %-11s %-7s %-60s %s%s" % ("ok" if ok else "FAIL", variant, trust, what, got,
                                         "" if want is None or ok else "  (expected %s)" % want), flush=True)


def passed(status):
    return "403" if status == 403 else "passed (%d)" % status


def want(ok):
    return None if ok is None else ("passed" if ok else "403")


def nginx(variant):
    conf = open(os.path.join(HERE, "nginx.conf.in")).read().replace("VARIANT_LINES", VARIANTS[variant])
    path = os.path.join(tempfile.gettempdir(), "doom-proxy-default.conf")
    open(path, "w", newline="\n").write(conf)
    subprocess.run(["docker", "cp", path, "doom-test-nginx:/etc/nginx/conf.d/default.conf"], check=True, env=env())
    subprocess.run(["docker", "exec", "doom-test-nginx", "nginx", "-s", "reload"], check=True, capture_output=True, env=env())
    time.sleep(1.5)


# The admin, straight to the gateway
logs = subprocess.run(["docker", "logs", "doom-test-proxy"], capture_output=True, text=True, env=env())
codes = re.findall(r"DOOM setup code: ([A-Z0-9-]+)", logs.stdout + logs.stderr)
r = req("host", "POST", HG + "owner/login", d="password=" + ADMIN_PW)
if "doomOwner" not in r["c"]:
    r = req("host", "POST", HG + "owner/setup", d="code=%s&password=%s" % (codes[-1] if codes else "", ADMIN_PW))
OWNER = r["c"]["doomOwner"]
AC = {"Cookie": "doomOwner=" + OWNER}
req("host", "POST", HG + "owner/settings", AC, "maxSessions=24")


def settings(form):
    r = req("host", "POST", HG + "owner/settings", AC, form)
    assert r["s"] == 200, r


def trust(on):
    settings("proxies=" + (NGINX_IP if on else ""))


def play(required):
    settings("playRequired=%s&playPassword=%s" % ("true" if required else "false", PLAY_PW if required else ""))


def you(where, base, extra=None):
    j = json.loads(req(where, "GET", base + "owner/state", dict(AC, **(extra or {})))["b"])
    return j["you"] + (" via " + j["via"] if j.get("via") else "")


def end_games():
    h = json.loads(req("host", "GET", HG + "health")["b"])
    for s in h.get("sessions", []):
        req("host", "POST", HG + "owner/end", AC, "session=" + s["ref"])


# A game kept running for the WebSocket handshakes: this "browser" owns it
BROWSER = secrets.token_hex(16)
GAME = str(uuid.uuid4())
BC = {"Cookie": "doombrowser=" + BROWSER}


def ensure_game():
    r = req("host", "GET", HG + "play?wad=DOOM1&skill=2&warp=1,1&session=" + GAME, BC)
    assert r["s"] == 200, r["s"]


# The browser run: the start page through nginx, its own Start Game button, about 30 s on the play
# page with keys held; the page's sockets and POSTs as its console reports them
INIT = ("(function(){var F=window.fetch;window.fetch=function(u,o){var m=(o&&o.method)||'GET';"
        "return F.apply(this,arguments).then(function(r){if(m==='POST')console.log('POST '+String(u).split('?')[0]+' '+r.status);return r;});};"
        "var W=window.WebSocket;var N=function(u,p){var s=p?new W(u,p):new W(u);"
        "s.addEventListener('open',function(){console.log('WS open');});"
        "s.addEventListener('close',function(e){console.log('WS close '+e.code);});return s;};"
        "N.prototype=W.prototype;N.CONNECTING=0;N.OPEN=1;N.CLOSING=2;N.CLOSED=3;window.WebSocket=N;"
        "window.open=function(){return null;};})();")


def browser(variant, t, expect_ok):
    os.makedirs(SHOTS, exist_ok=True)
    shot = os.path.join(SHOTS, "%s-%s.png" % (variant, t))
    steps = "\n".join([
        "init " + INIT,
        "open " + HN,
        "wait 20 typeof startSinglePlayer==='function' && document.getElementById('spMap').options.length>0",
        "eval document.getElementById('spWad').value",
        "eval (startSinglePlayer(), 1)",
        "wait 30 typeof SESSION_ID==='string' && !!document.getElementById('frame') && document.getElementById('frame').naturalWidth>0",
        "sleep 3000",
        "eval (document.getElementById('game-container').focus(), 1)",
        "key 27 150", "sleep 600", "key 40 150", "sleep 400", "key 27 150", "sleep 600",
        "key 38 2500",
        "key 39 800",
        "sleep 22000",
        "eval JSON.stringify({overlay:(document.querySelector('.ended-title')||{}).textContent||null,"
        "ws:_ws?_ws.readyState:null,ms:document.getElementById('latency')?document.getElementById('latency').textContent:null})",
        "shot " + shot,
    ])
    path = os.path.join(tempfile.gettempdir(), "doom-proxy-steps.txt")
    open(path, "w", newline="\n").write(steps)
    out = subprocess.run(["java", os.path.join(HERE, "Drive.java"), path], capture_output=True, text=True, timeout=240)
    lines = out.stdout.splitlines()
    state = next((l[5:] for l in reversed(lines) if l.startswith('eval "{')), '"{}"')
    try:
        st = json.loads(json.loads(state))
    except Exception:
        st = {"raw": state}
    ws_open = any(l == "console: WS open" for l in lines)
    posts = sorted(set(l[len("console: POST "):] for l in lines if l.startswith("console: POST ")))
    if expect_ok:
        got = "plays: ws open %s, overlay %s" % (ws_open, st.get("overlay"))
        record(variant, t, "browser: a game through nginx", got, "plays: ws open True, overlay None")
    else:
        got = "overlay %s" % st.get("overlay")
        record(variant, t, "browser: refused, the page says", got, "overlay Connection Lost")
    print("     posts: %s  state: %s  shot: %s" % (", ".join(posts) or "none", st, shot), flush=True)
    if out.returncode != 0:
        print(out.stderr[-2000:])


only = [a for a in sys.argv[1:] if not a.startswith("--")] or list(VARIANTS)
ensure_game()
for variant in only:
    nginx(variant)
    for on in (False, True):
        t = "trusted" if on else "not"
        trust(on)
        ok18135, ok80 = PASSES[(variant, on)]
        # The address the gateway sees
        record(variant, t, "address: client1 via nginx", you("doom-test-client1", CN), C1 + " via " + NGINX_IP if on else NGINX_IP)
        record(variant, t, "address: client1 via nginx, XFF 203.0.113.9 forged",
               you("doom-test-client1", CN, {"X-Forwarded-For": "203.0.113.9"}), C1 + " via " + NGINX_IP if on else NGINX_IP)
        record(variant, t, "address: client1 straight, XFF forged", you("doom-test-client1", CG, {"X-Forwarded-For": "203.0.113.9"}), C1)
        # Same-origin POSTs: the page's origin is where the browser addressed nginx
        pid = secrets.token_hex(16)
        ck = {"Cookie": "doomplayer=" + pid}
        record(variant, t, "POST player/signout, Origin 127.0.0.1:18135",
               passed(req("host", "POST", HN + "player/signout", dict(ck, Origin=ORIGIN_HN), "")["s"])[:6], want(ok18135))
        record(variant, t, "POST input, Origin 127.0.0.1:18135",
               passed(req("host", "POST", HN + "input?session=" + GAME, dict(BC, Origin=ORIGIN_HN), "")["s"])[:6], want(ok18135))
        record(variant, t, "POST player/signout, client1, Origin doom-test-nginx (port 80)",
               passed(req("doom-test-client1", "POST", CN + "player/signout", dict(ck, Origin=ORIGIN_CN), "")["s"])[:6], want(ok80))
        record(variant, t, "POST player/signout, Origin evil.example",
               req("host", "POST", HN + "player/signout", dict(ck, Origin="http://evil.example"), "")["s"], 403)
        record(variant, t, "POST signout, Origin evil + forged X-Forwarded-Host (info)", req("host", "POST", HN + "player/signout",
               dict(ck, **{"Origin": "http://evil.example", "X-Forwarded-Host": "evil.example"}), "")["s"], None)
        # The WebSocket, through nginx
        ensure_game()
        record(variant, t, "WebSocket handshake, Origin 127.0.0.1:18135",
               req("host", "WS", "ws://127.0.0.1:18135/system/doom-ws?session=" + GAME, dict(BC, Origin=ORIGIN_HN))["s"],
               101 if ok18135 else 403)
        record(variant, t, "WebSocket handshake, Origin evil.example",
               req("host", "WS", "ws://127.0.0.1:18135/system/doom-ws?session=" + GAME, dict(BC, Origin="http://evil.example"))["s"], 403)
        if "--no-browser" not in sys.argv:
            browser(variant, t, ok18135)
            end_games()
            ensure_game()

# Lockouts per client: the play password, five wrong guesses from client1 through nginx
if "--no-lockouts" not in sys.argv:
    nginx("http_host")
    for on in (True, False):
        t = "trusted" if on else "not"
        trust(on)
        play(True)
        codes = [req("doom-test-client1", "POST", CN + "auth", d="wrong-%d-guess" % i)["s"] for i in range(5)]
        record("lockout", t, "client1: five wrong play passwords", ",".join(map(str, codes)), "401,401,401,401,401")
        record("lockout", t, "client1: a sixth guess", req("doom-test-client1", "POST", CN + "auth", d="sixth-guess")["s"], 429)
        record("lockout", t, "client2 through nginx: the right password",
               req("doom-test-client2", "POST", CN + "auth", d=PLAY_PW)["s"], 200 if on else 429)
        if on:   # client1 is locked out by its own address: forging X-Forwarded-For doesn't help
            record("lockout", t, "client1 straight, XFF forged: the right password",
                   req("doom-test-client1", "POST", CG + "auth", {"X-Forwarded-For": "198.51.100.7"}, PLAY_PW)["s"], 429)
            record("lockout", t, "client1 via nginx, XFF forged: the right password",
                   req("doom-test-client1", "POST", CN + "auth", {"X-Forwarded-For": "198.51.100.7"}, PLAY_PW)["s"], 429)
        play(False)
    trust(False)

end_games()
print("failed", fails)
sys.exit(1 if fails else 0)
