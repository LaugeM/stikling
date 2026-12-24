"""Checks Stikling on an Android phone connected over adb, through the Chrome DevTools Protocol of
Brave or Chrome on the phone. docs/dev/phone.md says when and how to use it.

usage:
  python tools/phone/phone.py check [--path /] [--no-sync] [--js EXPR]
      Closes every tab but the visible Stikling tab, presses Reload on the "new version" bar and
      waits for the new version, syncs and waits for the sync to end, then prints a summary.
  python tools/phone/phone.py eval EXPR          JavaScript in the visible Stikling tab
  python tools/phone/phone.py idb STORE [--match TEXT] [--last N] [--fields a,b]
                                                 records from the app's IndexedDB
  python tools/phone/phone.py capture SECONDS [reload]
                                                 console errors and failed requests
  python tools/phone/phone.py tabs               page tabs and whether each is visible
  python tools/phone/phone.py shot [NAME]        a 360 px wide screenshot over adb

Set PHONE_SERIAL when more than one phone is connected. Needs adb on PATH, and
websocket-client and Pillow in the Python that runs it: pip install websocket-client pillow, or
Debian's python3-websocket and python3-pil, which need no virtual environment.
"""
import io
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.request

PORT = int(os.environ.get("CDP_PORT", "9222"))
# 127.0.0.1 and not localhost: on Windows, localhost tries IPv6 first and each call waits 2 s
HOST = f"127.0.0.1:{PORT}"


def pick_serial(devices_output, wanted=None):
    """The serial to use from `adb devices`. A phone connected both by USB and over wifi shows
    twice, so USB comes first."""
    online = [l.split()[0] for l in devices_output.splitlines()[1:] if l.strip().endswith("\tdevice")]
    if wanted:
        return wanted if wanted in online else None
    usb = [s for s in online if ":" not in s]
    return (usb or online or [None])[0]


def serial():
    out = subprocess.run(["adb", "devices"], capture_output=True, text=True).stdout
    found = pick_serial(out, os.environ.get("PHONE_SERIAL"))
    if not found:
        sys.exit("no phone: connect it by USB, or adb connect <ip>:5555")
    return found


def adb(*args):
    return subprocess.run(["adb", "-s", serial(), *args], capture_output=True,
                          env={**os.environ, "MSYS_NO_PATHCONV": "1"}).stdout


def forward():
    adb("forward", f"tcp:{PORT}", "localabstract:chrome_devtools_remote")


def http(path):
    return json.load(urllib.request.urlopen(f"http://{HOST}{path}", timeout=5))


class Tab:
    def __init__(self, target, timeout=60):
        try:
            import websocket
        except ImportError:
            sys.exit("phone.py needs websocket-client: pip install websocket-client")
        self.target = target
        url = target["webSocketDebuggerUrl"].replace("ws://localhost", "ws://127.0.0.1")
        self.ws = websocket.create_connection(url, timeout=timeout, suppress_origin=True)
        self.i = 0

    def call(self, method, params=None):
        self.i += 1
        self.ws.send(json.dumps({"id": self.i, "method": method, "params": params or {}}))
        while True:
            m = json.loads(self.ws.recv())
            if m.get("id") == self.i:
                return m

    def eval(self, expr):
        r = self.call("Runtime.evaluate", {"expression": expr, "awaitPromise": True, "returnByValue": True})
        res = r.get("result", {})
        if "exceptionDetails" in res:
            d = res["exceptionDetails"]
            raise RuntimeError(d.get("exception", {}).get("description") or d.get("text"))
        return res.get("result", {}).get("value")

    def close(self):
        self.ws.close()


def pages():
    return [t for t in http("/json") if t.get("type") == "page"]


def visibility(target, timeout=3):
    """visible, hidden, or frozen when the tab doesn't answer within the timeout."""
    try:
        tab = Tab(target, timeout=timeout)
        v = tab.eval("document.visibilityState")
        tab.close()
        return v
    except Exception:
        return "frozen"


def sort_tabs(tabs, ask):
    """The visible Stikling tab, or None, and the other tabs with what each answered. A phone that
    has just woken can take more than 3 s to answer, so when no Stikling tab is visible the ones
    that didn't answer are asked again with more time."""
    # Brave keeps an internal blank page that isn't a tab and can't be closed
    tabs = [(t, ask(t, 3)) for t in tabs if t.get("url")]
    stikling = lambda t: "stikling" in t["url"]
    if not any(stikling(t) and v == "visible" for t, v in tabs):
        tabs = [(t, ask(t, 20) if stikling(t) and v == "frozen" else v) for t, v in tabs]
    found = next((t for t, v in tabs if stikling(t) and v == "visible"), None)
    return found, [(t, v) for t, v in tabs if t is not found]


def visible_tab(clean=True):
    """The visible Stikling tab. With clean, the other tabs are closed: a hidden or frozen
    Stikling tab can hold the database and the sync lock, and reads then hang."""
    forward()
    try:
        tabs = pages()
    except Exception:
        sys.exit("no DevTools on the phone: open Stikling in Brave or Chrome first")
    found, others = sort_tabs(tabs, visibility)
    if not found:
        seen = ", ".join(f"{v} {t['url']}" for t, v in others) or "none"
        sys.exit("no visible Stikling tab: open https://stikling.app/ on the phone and unlock the screen. "
                 f"No tab was closed. Tabs: {seen}")
    if clean:
        for t, v in others:
            urllib.request.urlopen(f"http://{HOST}/json/close/{t['id']}", timeout=5).read()
            print(f"closed {v} tab {t['url']}")
    return Tab(found)


# Reads the "new version" bar and presses its Reload button
BANNER = """(() => { const b = document.querySelector('.update-banner');
  if (!b) return null; const text = b.innerText.trim();
  const button = b.querySelector('.btn-primary'); if (button) button.click();
  return text + (button ? ' [pressed ' + button.innerText.trim() + ']' : ''); })()"""

READY = "!!document.querySelector('main') && !document.querySelector('.update-banner .spinner-border')"

# The app syncs when the page becomes visible. Nudge it, then wait until the sync lock is free.
SYNC = """(async () => {
  let id = null; try { id = localStorage.getItem('stikling-open-collection'); } catch {}
  const lock = 'stikling-sync-' + (id ? 'stikling-' + id : 'stikling');
  const busy = async () => { const q = await navigator.locks.query();
    return [...q.held, ...q.pending].some(l => l.name === lock); };
  document.dispatchEvent(new Event('visibilitychange'));
  const start = Date.now(); let seen = false;
  while (Date.now() - start < 45000) {
    const b = await busy(); seen ||= b;
    if (seen && !b) break;
    if (!seen && Date.now() - start > 4000) break;
    await new Promise(r => setTimeout(r, 200));
  }
  const still = await busy();
  return (seen ? 'synced' : 'no sync ran (signed out or offline?)')
    + (still ? ', STILL RUNNING after 45 s' : '') + ' in ' + (Date.now() - start) + ' ms';
})()"""

SUMMARY = r"""(() => ({ url: location.pathname + location.search,
  title: document.querySelector('main h1')?.innerText.trim(),
  status: [...document.querySelectorAll('[role=status],[role=alert]')].filter(e => e.checkVisibility())
    .map(e => e.innerText.trim().replace(/\s+/g, ' ')).filter(Boolean).slice(0, 4),
  appError: document.querySelector('#blazor-error-ui')?.checkVisibility() || undefined,
  online: navigator.onLine }))()"""


def wait_ready(tab, origin, seconds=60):
    """Waits for a new page load (a new timeOrigin) to show the app."""
    end = time.time() + seconds
    while time.time() < end:
        try:
            if tab.eval("performance.timeOrigin") != origin and tab.eval(READY):
                return True
        except Exception:
            # The tab reloads under the connection, so connect again
            time.sleep(1)
            try:
                tab.close()
                tab.__init__(tab.target)
            except Exception:
                pass
        time.sleep(0.5)
    return False


def cmd_check(args):
    started = time.time()
    tab = visible_tab()
    path = arg(args, "--path")
    if path:
        origin = tab.eval("performance.timeOrigin")
        tab.eval(f"location.assign({json.dumps('https://stikling.app' + path)})")
        wait_ready(tab, origin)
    for _ in range(30):
        if tab.eval(READY):
            break
        time.sleep(0.5)
    banner = tab.eval(BANNER)
    if banner:
        print("NEW VERSION BAR:", banner)
        origin = tab.eval("performance.timeOrigin")
        print("now on the new version" if wait_ready(tab, origin) else "RELOAD DIDN'T FINISH in 60 s: look at the screen")
        again = tab.eval("document.querySelector('.update-banner')?.innerText")
        if again:
            print("BAR STILL SHOWS:", again)
    else:
        print("no new version bar")
    if "--no-sync" not in args:
        print("sync:", tab.eval(SYNC))
    print(json.dumps(tab.eval(SUMMARY), ensure_ascii=False))
    js = arg(args, "--js")
    if js:
        print(json.dumps(tab.eval(js), ensure_ascii=False, indent=1))
    print(f"({time.time() - started:.1f} s)")


IDB = """(async (store, match, last, fields) => {
  let id = null; try { id = localStorage.getItem('stikling-open-collection'); } catch {}
  const db = await new Promise((ok, no) => { const r = indexedDB.open(id ? 'stikling-' + id : 'stikling');
    r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error);
    r.onblocked = () => no(new Error('blocked: another tab holds the database')); });
  const all = await new Promise((ok, no) => { const r = db.transaction(store).objectStore(store).getAll();
    r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); });
  db.close();
  let rows = match ? all.filter(x => JSON.stringify(x).toLowerCase().includes(match.toLowerCase())) : all;
  const total = rows.length;
  const when = x => x.at ?? x.date ?? x.updatedAt ?? x.createdAt ?? '';
  rows = rows.sort((a, b) => String(when(a)).localeCompare(String(when(b)))).slice(-last);
  if (fields) rows = rows.map(x => Object.fromEntries(fields.map(f => [f, x[f]])));
  // Empty fields only cost reading
  rows = rows.map(x => Object.fromEntries(Object.entries(x).filter(([, v]) =>
    v !== null && v !== undefined && !(Array.isArray(v) && v.length === 0))));
  return { total, rows };
})"""


def cmd_idb(args):
    fields = arg(args, "--fields")
    expr = (f"{IDB}({json.dumps(args[0])}, {json.dumps(arg(args, '--match'))}, {int(arg(args, '--last') or 10)}, "
            f"{json.dumps(fields.split(',') if fields else None)})")
    print(json.dumps(visible_tab().eval(expr), ensure_ascii=False, indent=1))


def cmd_capture(args):
    tab = visible_tab()
    for method in ["Runtime.enable", "Log.enable", "Network.enable"]:
        tab.call(method)
    if len(args) > 1 and args[1] == "reload":
        tab.i += 1
        tab.ws.send(json.dumps({"id": tab.i, "method": "Page.reload", "params": {}}))
    tab.ws.settimeout(1)
    requests, end = {}, time.time() + float(args[0])
    while time.time() < end:
        try:
            m = json.loads(tab.ws.recv())
        except Exception:
            continue
        e, p = m.get("method"), m.get("params", {})
        if e == "Runtime.consoleAPICalled" and p["type"] in ("error", "warning"):
            print("CONSOLE", p["type"], " ".join(str(a.get("value", a.get("description", "")))[:300] for a in p["args"]))
        elif e == "Runtime.exceptionThrown":
            print("EXCEPTION", json.dumps(p["exceptionDetails"])[:600])
        elif e == "Log.entryAdded" and p["entry"]["level"] in ("error", "warning"):
            print("LOG", p["entry"]["text"][:300], p["entry"].get("url", ""))
        elif e == "Network.requestWillBeSent":
            requests[p["requestId"]] = p["request"]["url"]
        elif e == "Network.loadingFailed":
            print("FAILED", requests.get(p["requestId"], "?")[:150], p.get("errorText"), p.get("blockedReason") or "")
        elif e == "Network.responseReceived" and p["response"]["status"] >= 400:
            print("HTTP", p["response"]["status"], p["response"]["url"][:150])
        elif e == "Network.loadingFinished":
            requests.pop(p["requestId"], None)
    print("STILL PENDING", [u[:120] for u in requests.values()][:20])


def cmd_tabs(_):
    forward()
    print("browser:", http("/json/version").get("Android-Package"))
    for t in pages():
        if t.get("url"):
            print(visibility(t), t["url"], t["id"])


def cmd_shot(args):
    from PIL import Image
    img = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p"))).convert("RGB")
    img = img.resize((360, img.height * 360 // img.width))
    out = os.path.join(tempfile.gettempdir(), (args[0] if args else "phone") + ".jpg")
    img.save(out, quality=70)
    print(out)


def arg(args, name):
    if name in args and args.index(name) + 1 < len(args):
        return args[args.index(name) + 1]
    return None


COMMANDS = {"check": cmd_check, "idb": cmd_idb, "capture": cmd_capture, "tabs": cmd_tabs, "shot": cmd_shot,
            "eval": lambda a: print(json.dumps(visible_tab().eval(a[0]), ensure_ascii=False, indent=1))}

if __name__ == "__main__":
    if len(sys.argv) < 2 or sys.argv[1] not in COMMANDS:
        sys.exit(__doc__)
    sys.stdout.reconfigure(encoding="utf-8")
    COMMANDS[sys.argv[1]](sys.argv[2:])
