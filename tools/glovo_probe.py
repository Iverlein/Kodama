#!/usr/bin/env python3
"""Glovo protocol probe for working on Kodama's Glovo connector.

Signs in as Glovo's Android app does (a device of its own, email and password,
the second-factor code) and reads any API path with that session, refreshing
it when it runs out. The session is kept in the desktop's Secret Service
(python-secretstorage) and never printed; the password comes from the
environment, put there by `secret-run exec`. docs/glovo-protocol.md describes
what it reads.

  secret-run exec GLOVO_PASSWORD=title:Glovo -- glovo_probe.py --interface eno1 password
  glovo_probe.py --interface eno1 code             # send the code; repeat for Glovo's next way (SMS, SMS, a call)
  glovo_probe.py --interface eno1 code --method WHATSAPP   # another way it offers
  glovo_probe.py --interface eno1 code 1234        # check it; the session is stored
  glovo_probe.py get /v1/customers/orders/status?includeScheduled=true
  glovo_probe.py track <orderId>                   # tracking/init, then the order's live status
  glovo_probe.py refresh                           # turn the session over now

The account's email is the UserName of the keyring entry (--entry, default
"Glovo"), read in-process, or GLOVO_USER. Glovo's CloudFront refuses the
sign-in calls (/oauth/token, the 2FA ones) from VPN and hosting addresses with
an HTML 403; --interface DEV sends every call out of that network device
(SO_BINDTODEVICE), such as the home line beside a VPN, and --socks PORT
through socks5h://127.0.0.1:PORT. Answers are printed with tokens, names,
phone numbers and addresses redacted and long lists cut (--full: whole lists).
Needs python-requests and python-secretstorage.
"""
import argparse, json, os, re, socket, sys, time, uuid
import requests
from requests.adapters import HTTPAdapter
from urllib3.connection import HTTPConnection

API = "https://api.glovoapp.com"
APP_VERSION, APP_BUILD, TUI_SDK = "2026.51.0", "432130", "3.6.0"
SECRET_ATTRS = {"service": "kodama-glovo-probe", "account": "session"}
SECRETY = re.compile(r"(token|secret|password|urn|phone|email|address|name|latitude|longitude|street|courier)", re.I)
HTTP = requests.Session()


def bind(device):
    """Every later call leaves through this network device."""
    opts = HTTPConnection.default_socket_options + [(socket.SOL_SOCKET, socket.SO_BINDTODEVICE, device.encode())]

    class Bound(HTTPAdapter):
        def init_poolmanager(self, *a, **kw):
            kw["socket_options"] = opts
            return super().init_poolmanager(*a, **kw)

    HTTP.mount("https://", Bound())
    HTTP.mount("http://", Bound())


def socks(port):
    if port:
        p = f"socks5h://127.0.0.1:{port}"
        HTTP.proxies.update({"https": p, "http": p})


def redact(o, full=False, maxstr=80):
    if isinstance(o, dict):
        return {k: ("<redacted>" if SECRETY.search(k) and isinstance(v, (str, int, float)) and not isinstance(v, bool)
                    else redact(v, full, maxstr)) for k, v in o.items()}
    if isinstance(o, list):
        if full:
            return [redact(x, full, maxstr) for x in o]
        return [redact(x, full, maxstr) for x in o[:6]] + ([f"... {len(o)} items"] if len(o) > 6 else [])
    if isinstance(o, str) and not full and len(o) > maxstr:
        return o[:maxstr] + f"...({len(o)})"
    return o


def show(r, full=False):
    try:
        body = r.json()
    except ValueError:
        body = {"text": r.text[:300]}
    print(json.dumps(redact(body, full), indent=1, ensure_ascii=False))
    return body


def _collection():
    import secretstorage
    return secretstorage.get_default_collection(secretstorage.dbus_init())


def _session_collection():
    """The keyring on the user bus, whatever bus the caller has: under `secret-run` the default is another one."""
    import secretstorage
    old = os.environ.get("DBUS_SESSION_BUS_ADDRESS")
    os.environ["DBUS_SESSION_BUS_ADDRESS"] = f"unix:path=/run/user/{os.getuid()}/bus"
    try:
        return secretstorage.get_default_collection(secretstorage.dbus_init())
    finally:
        if old is None:
            del os.environ["DBUS_SESSION_BUS_ADDRESS"]
        else:
            os.environ["DBUS_SESSION_BUS_ADDRESS"] = old


def load_session():
    for it in _session_collection().search_items(SECRET_ATTRS):
        return json.loads(it.get_secret().decode())
    sys.exit("no session: sign in with `password` first")


def store_session(s):
    col = _session_collection()
    col.create_item("Glovo probe session (Kodama)", SECRET_ATTRS, json.dumps(s).encode(), replace=True)
    if not any(json.loads(it.get_secret().decode()) == s for it in col.search_items(SECRET_ATTRS)):
        sys.exit("the Secret Service did not keep the session")


def headers(s=None, language="en"):
    """The headers Glovo's Android app sends on every call (its interceptor oai), with the device and the session."""
    h = {
        "Accept": "application/json",
        "Accept-Language": language,
        "User-Agent": "okhttp/4.12.0",
        "Glovo-App-Platform": "Android",
        "Glovo-App-Type": "customer",
        "Glovo-App-Version": APP_VERSION,
        "Glovo-App-Build": APP_BUILD,
        "Glovo-App-Development-State": "Production",
        "Glovo-Client-Info": f"android-customer/{APP_VERSION}-{APP_BUILD}-Production",
        "Glovo-API-Version": "14",
        "Glovo-Language-Code": language,
        "Glovo-Device-OSVersion": "17",
        "Glovo-Request-Id": str(uuid.uuid4()),
        "Glovo-Request-TTL": "20000",
    }
    if s and s.get("urn"):
        h["Glovo-Device-URN"] = s["urn"]
    if s and s.get("accessToken"):
        h["Authorization"] = s["accessToken"]  # no "Bearer": the app sends the token bare
    return h


def take_tokens(s, t):
    s.update(accessToken=t["accessToken"], refreshToken=t["refreshToken"], expiresAt=time.time() + int(t.get("expiresIn") or 0))
    s.pop("twoFactorToken", None)
    s.pop("offer", None)
    store_session(s)
    return s


def refresh(s, a):
    r = HTTP.post(API + "/oauth/refresh", json={"refreshToken": s["refreshToken"]},
                  headers=headers(dict(s, accessToken=""), a.language), timeout=30)
    print(f"POST /oauth/refresh -> {r.status_code}")
    if r.status_code != 200:
        show(r)
        sys.exit(1)
    t = r.json()
    rotated = t["refreshToken"] != s["refreshToken"]
    take_tokens(s, t)
    print(f"refreshed: expires in {t.get('expiresIn')} s, tokenType {t.get('tokenType')!r}, refresh token turned over: {rotated}")
    return s


def session(a, force=False):
    s = load_session()
    if not s.get("refreshToken"):
        sys.exit("the sign-in is not finished: pass the second factor with `code`")
    if force or time.time() > s.get("expiresAt", 0) - 60:
        s = refresh(s, a)
    return s


def register_device(a):
    """POST /identity/v4/devices as the app; Glovo answers 400 unless at least one fingerprint is sent."""
    body = {
        "osVersion": "17", "appVersion": APP_VERSION, "androidId": uuid.uuid4().hex[:16], "model": "Pixel 9",
        "manufacturerId": "Google",
        "extraDeviceInfo": {"screenWidth": 1080, "screenHeight": 2400, "timezoneOffset": -60},
        "fingerprints": [{"provider": "CWUID", "fingerprint": str(uuid.uuid4())}],
    }
    r = HTTP.post(API + "/identity/v4/devices", json=body, headers=headers(language=a.language), timeout=30)
    print(f"POST /identity/v4/devices -> {r.status_code}")
    if r.status_code not in (200, 201):
        show(r)
        sys.exit(1)
    return r.json()["urn"]


def entry_user_name(title):
    """The UserName attribute of a KeePassXC entry, read in-process and never printed."""
    for it in _collection().search_items({"Title": title}):
        name = it.get_attributes().get("UserName")
        if name:
            return name
    sys.exit(f"no UserName on the keyring entry {title!r}")


def cmd_password(a):
    password = os.environ.get("GLOVO_PASSWORD") or sys.exit("GLOVO_PASSWORD is not set: run under `secret-run exec`")
    user = os.environ.get("GLOVO_USER") or entry_user_name(a.entry)
    s = {"urn": register_device(a)}
    r = HTTP.post(API + "/oauth/token", json={"grantType": "password", "username": user, "password": password},
                  headers=headers(s, a.language), timeout=30)
    print(f"POST /oauth/token -> {r.status_code}")
    if r.status_code != 200:
        show(r)
        sys.exit(1)
    body = r.json()
    if body.get("twoFactor"):
        s["twoFactorToken"] = body["twoFactor"]["twoFactorToken"]
        store_session(s)
        print(f"Glovo asks for a second factor (valid {body['twoFactor'].get('expiresIn')} s): send the code with `code`")
        return
    take_tokens(s, body["access"])
    print(f"signed in: expires in {body['access'].get('expiresIn')} s; stored in the Secret Service")


def cmd_code(a):
    s = load_session()
    if not s.get("twoFactorToken"):
        sys.exit("no second factor is pending")
    if a.code:
        r = HTTP.post(API + "/oauth/2fa/phone_verification/validate", json={"twoFactorToken": s["twoFactorToken"], "code": a.code},
                      headers=headers(s, a.language), timeout=30)
        print(f"POST /oauth/2fa/phone_verification/validate -> {r.status_code}")
        if r.status_code != 200:
            show(r)
            sys.exit(1)
        t = r.json()
        take_tokens(s, t)
        print(f"signed in: expires in {t.get('expiresIn')} s; stored in the Secret Service")
        return
    # As the app: `start` once per token, by SMS; then `next_step` naming a way the last answer offered, after its wait.
    offer = s.get("offer")
    if offer is None:
        step, method = "start", a.method or "SMS"
    else:
        step, method = "next_step", a.method or offer["next"]
        if not method:
            sys.exit("Glovo offers no further way for this sign-in: start again with `password`")
        wait = offer["at"] - time.time()
        if wait > 0:
            print(f"waiting {wait:.0f} s, as Glovo asks, before {method}", flush=True)
            time.sleep(wait)
    body = {"twoFactorToken": s["twoFactorToken"], "selectedVerificationMethod": method}
    r = HTTP.post(API + f"/oauth/2fa/phone_verification/{step}", json=body, headers=headers(s, a.language), timeout=30)
    print(f"POST /oauth/2fa/phone_verification/{step} {method} -> {r.status_code}")
    if r.ok:
        o = r.json()
        s["offer"] = {"next": o.get("nextStep") or "", "at": time.time() + (o.get("remainingTimeUntilNextStep") or 0)}
        store_session(s)
    phone = str((r.json() if r.ok else {}).get("phoneNumber") or "")
    if phone:
        print(f"sent to the number ending {phone[-2:]}")
    show(r)


def get(url, s, a, extra=None):
    full = url if url.startswith("http") else API + url
    r = HTTP.get(full, headers=headers(s, a.language) | (extra or {}), timeout=30)
    print(f"GET {full.split('?')[0]} -> {r.status_code}")
    return r


def cmd_get(a):
    show(get(a.path, session(a), a), a.full)


def cmd_track(a):
    s = session(a)
    init = show(get(f"/v1/customer/orders/tracking/init?orderIds={a.order_id}", s, a), a.full)
    for o in init.get("orders") or []:
        url = f"https://{o['countryCode'].lower()}.usehurrier.com/api/tui/v1/tracking/orders/{o['orderId']}"
        extra = {"Global-Entity-Id": o.get("globalEntityId", ""), "TUI-App-Platform": "Android", "TUI-App-Version": APP_VERSION,
                 "TUI-Sdk-Version": TUI_SDK, "TUI-Request-Id": str(uuid.uuid4()), "TUI-Timezone": os.path.realpath("/etc/localtime").partition("zoneinfo/")[2] or "UTC"}
        show(get(url, s, a, extra), a.full)


def cmd_refresh(a):
    session(a, force=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--interface", help="send every call out of this network device (SO_BINDTODEVICE)")
    ap.add_argument("--socks", type=int, help="SOCKS5 port on 127.0.0.1 to send every call through")
    ap.add_argument("--language", default="en")
    ap.add_argument("--full", action="store_true", help="print lists whole (still without tokens and personal fields)")
    sub = ap.add_subparsers(dest="cmd", required=True)
    pw = sub.add_parser("password", help="sign in as the Android app; run under secret-run exec GLOVO_PASSWORD=title:<entry>")
    pw.add_argument("--entry", default="Glovo", help="keyring entry whose UserName is the account's email")
    pw.set_defaults(fn=cmd_password)
    c = sub.add_parser("code", help="second factor: without CODE sends it, with CODE checks it")
    c.add_argument("code", nargs="?")
    c.add_argument("--method", choices=["SMS", "WHATSAPP", "TTS"], help="how to send it; SMS first, then what Glovo offers next (TTS is a call)")
    c.set_defaults(fn=cmd_code)
    g = sub.add_parser("get"); g.add_argument("path"); g.set_defaults(fn=cmd_get)
    t = sub.add_parser("track"); t.add_argument("order_id"); t.set_defaults(fn=cmd_track)
    sub.add_parser("refresh").set_defaults(fn=cmd_refresh)
    a = ap.parse_args()
    if a.interface:
        bind(a.interface)
    socks(a.socks)
    a.fn(a)


if __name__ == "__main__":
    main()
