#!/usr/bin/env python3
"""Pachca protocol probe for working on Kodama's Pachca connector.

Signs in by QR as a device of its own, reads any client API path, and listens to
the realtime socket, printing what arrives with tokens redacted. The session jwt
is kept in the desktop's Secret Service (python-secretstorage) and handed back
through PACHCA_JWT; it is never printed. docs/pachca-protocol.md describes what
it reads.

  pachca_probe.py login [--qr-link URL]        # else the QR is read from the screen (grim + zbarimg)
  PACHCA_JWT=… PACHCA_USER_ID=<profile id> pachca_probe.py get workspaces
  PACHCA_JWT=… PACHCA_USER_ID=… pachca_probe.py listen --sub '/activity/{pid}{ptoken}' --sub '/device/{sjwt}'

--socks PORT sends everything through socks5h://127.0.0.1:PORT, for networks whose
exit Pachca filters. Needs python-requests, python-socketio, python-websocket-client,
python-pysocks and python-python-socks.
"""
import argparse, json, os, re, subprocess, sys, time, tempfile
import requests

API = "https://api.pachca.com/api/v3/"
UA = "Google Pixel; 17; 2.75.2"
HDR = {"platform": "android", "x-api": "true", "User-Agent": UA, "Accept": "application/json"}
SECRET_ATTRS = {"service": "kodama-pachca-probe", "account": "session"}
SECRETY = re.compile(r"(jwt|token|secret|password|api_key)$", re.I)


def proxies(port):
    if not port:
        return {}
    p = f"socks5h://127.0.0.1:{port}"
    return {"https": p, "http": p}


def redact(o, depth=0, maxstr=60):
    if isinstance(o, dict):
        return {k: ("<redacted>" if SECRETY.search(k) and isinstance(v, str) else redact(v, depth + 1, maxstr)) for k, v in o.items()}
    if isinstance(o, list):
        return [redact(x, depth + 1, maxstr) for x in o[:5]] + ([f"... {len(o)} items"] if len(o) > 5 else [])
    if isinstance(o, str) and len(o) > maxstr:
        return o[:maxstr] + f"...({len(o)})"
    return o


def store_secret(value, label):
    import secretstorage
    conn = secretstorage.dbus_init()
    col = secretstorage.get_default_collection(conn)
    for it in col.search_items(SECRET_ATTRS):
        it.delete()
    col.create_item(label, SECRET_ATTRS, value.encode(), replace=True)


def qr_code_from_screen():
    with tempfile.TemporaryDirectory() as d:
        png = os.path.join(d, "s.png")
        subprocess.run(["grim", png], check=True)
        r = subprocess.run(["zbarimg", "-q", "--raw", png], capture_output=True, text=True)
    for line in r.stdout.splitlines():
        m = re.search(r"pachca\.com/qr#(.+)$", line.strip())
        if m:
            return m.group(1)
    return None


def cmd_login(a):
    code = None
    if a.qr_link:
        m = re.search(r"pachca\.com/qr#(.+)$", a.qr_link.strip())
        code = m.group(1) if m else a.qr_link.strip()
    else:
        code = qr_code_from_screen()
    if not code:
        sys.exit("no Pachca QR (…pachca.com/qr#…) found on screen")
    print(f"QR found, code length {len(code)}")
    s = requests.Session(); s.headers.update(HDR); s.proxies.update(proxies(a.socks))
    body = {"code": code, "device": {"name": a.device_name, "platform": "Android", "app_version": "2.75.2"}}
    r = s.post(API + "auth/qr/claim", json=body, timeout=30)
    print("claim", r.status_code)
    try:
        j = r.json()
    except Exception:
        sys.exit(r.text[:500])
    print(json.dumps(redact(j), ensure_ascii=False))
    data = j.get("data") or {}
    ct = data.get("claim_token")
    if not ct:
        sys.exit(2)
    print("VERIFY DIGITS:", data.get("verification_digits"), flush=True)
    interval = max(1, int(data.get("interval") or 2))
    deadline = time.time() + a.wait
    while time.time() < deadline:
        time.sleep(interval)
        r = s.post(API + "auth/qr/token", json={"claim_token": ct}, timeout=30)
        try:
            j = r.json()
        except Exception:
            print("token", r.status_code, r.text[:200]); continue
        if r.status_code == 200 and j.get("jwt"):
            store_secret(j["jwt"], "Kodama Pachca probe session")
            print("signed in: account_id", j.get("account_id"), "is_new", j.get("is_new"), "- session stored in the Secret Service")
            return
        st = (j.get("data") or {}).get("status")
        print("token", r.status_code, json.dumps(redact(j), ensure_ascii=False), flush=True)
        if r.status_code not in (200, 202) or st in ("expired", "rejected", "declined"):
            sys.exit(1)
        interval = max(1, int((j.get("data") or {}).get("interval") or interval))
    sys.exit("timed out")


def session(a):
    tok = os.environ.get("PACHCA_JWT")
    if not tok:
        sys.exit("PACHCA_JWT not set (run under secret-run)")
    s = requests.Session(); s.headers.update(HDR); s.headers["Authorization"] = "Bearer " + tok
    s.proxies.update(proxies(a.socks))
    s.headers["x-version"] = "3.14"
    if os.environ.get("PACHCA_USER_ID"):
        s.headers["user-id"] = os.environ["PACHCA_USER_ID"]
    return s


def cmd_get(a):
    s = session(a)
    r = s.get(API + a.path, params=dict(p.split("=", 1) for p in a.param), timeout=30)
    print(a.path, r.status_code, r.headers.get("content-type"))
    try:
        j = r.json()
    except Exception:
        print(r.text[:400]); return
    print(json.dumps(redact(j, maxstr=a.maxstr), ensure_ascii=False, indent=1)[: a.limit])


def cmd_listen(a):
    import socketio
    s = session(a)
    p = s.get(API + "workspaces", timeout=30).json()["data"][0]["workspaces"][0]["actual_profile"]
    pid, pjwt, ws, ptok = p["id"], p["jwt"], p.get("workspace_ids") or [], p.get("token") or ""
    sjwt = os.environ["PACHCA_JWT"]
    print("profile id", pid, "workspaces", ws)
    import uuid
    ws_opts = {"header": {"User-Agent": UA}}
    if a.socks:
        ws_opts.update({"http_proxy_host": "127.0.0.1", "http_proxy_port": a.socks, "proxy_type": "socks5h"})
    sio = socketio.Client(reconnection=False, logger=False, engineio_logger=False, websocket_extra_options=ws_opts)
    q = f"token={pjwt}&workspace_ids={','.join(map(str, ws))}&device_id={uuid.uuid4()}"

    @sio.event
    def connect():
        print("connected sid", sio.sid, flush=True)
        for path in a.sub:
            shown = path
            path = path.replace("{pid}", str(pid)).replace("{ptoken}", ptok).replace("{sjwt}", sjwt)
            sio.emit("subscribe", path)
            print("subscribe", shown.replace("{pid}", str(pid)))

    @sio.event
    def disconnect(*x):
        print("disconnected", x, flush=True)

    @sio.on("*")
    def any_event(event, *args):
        print("EVENT", event, json.dumps(redact(list(args), maxstr=a.maxstr), ensure_ascii=False)[:a.limit], flush=True)

    sio.connect(f"https://wss.pachca.com/?{q}", transports=["websocket"], socketio_path="socket.io",
                wait_timeout=20)
    print("transport", sio.transport(), flush=True)
    sio.sleep(a.seconds)
    sio.disconnect()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--socks", type=int, default=0, help="local SOCKS5 port to go through")
    sub = ap.add_subparsers(dest="cmd", required=True)
    l = sub.add_parser("login"); l.add_argument("--device-name", default="Kodama probe"); l.add_argument("--qr-link"); l.add_argument("--wait", type=int, default=180)
    g = sub.add_parser("get"); g.add_argument("path"); g.add_argument("param", nargs="*"); g.add_argument("--limit", type=int, default=6000); g.add_argument("--maxstr", type=int, default=60)
    w = sub.add_parser("listen"); w.add_argument("--seconds", type=int, default=60); w.add_argument("--sub", action="append", default=[]); w.add_argument("--limit", type=int, default=1500); w.add_argument("--maxstr", type=int, default=40)
    a = ap.parse_args()
    {"login": cmd_login, "get": cmd_get, "listen": cmd_listen}[a.cmd](a)


if __name__ == "__main__":
    main()
