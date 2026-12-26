#!/usr/bin/env python3
"""Drives the real app on an emulator against a throwaway sshd on the same machine.

usage: emulator_test.py <old.apk> <new.apk> <rotated.apk> <lab folder> <output folder>

The old app makes the server, the key and the trust; everything after the update has to live with them.
"""
import getpass, os, re, subprocess, sys, time
import xml.etree.ElementTree as ET

OLD, NEW, ROTATED, LAB, OUT = sys.argv[1:6]
PKG, PORT = "app.vpsbuddy", "2299"
CODE = "cz.netbite.sshpal"  # the Kotlin package kept the old name
os.makedirs(OUT, exist_ok=True)
results = []
BEGAN = time.time()


def adb(*args, check=False, binary=False):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=120)
    if check and r.returncode:
        raise RuntimeError(f"adb {args[:3]}: {r.stdout.decode(errors='replace')}{r.stderr.decode(errors='replace')}")
    return r.stdout if binary else (r.stdout + r.stderr).decode(errors="replace")


trail, seen_line = [], [""]


def shell(cmd):
    out = adb("shell", cmd)
    # What the first window's prompt shows after every touch and key: text nobody typed can be traced to its moment.
    if cmd.startswith("input") and LAB:
        lines = tmux("capture-pane", "-p", "-t", "=work:0").strip().splitlines()
        now = lines[-1] if lines else ""
        if now != seen_line[0]: trail.append(f"{time.time() - BEGAN:6.0f}s  {cmd[:70]}  =>  {now[:90]}")
        seen_line[0] = now
    return out


def shot(name):
    with open(f"{OUT}/{name}.png", "wb") as f:
        f.write(adb("exec-out", "screencap", "-p", binary=True))


def nodes():
    for _ in range(4):
        shell("uiautomator dump /sdcard/ui.xml >/dev/null 2>&1")
        xml = adb("exec-out", "cat", "/sdcard/ui.xml", binary=True).decode(errors="replace")
        if "<hierarchy" in xml:
            return list(ET.fromstring(xml[xml.index("<?xml"):]).iter("node"))
        time.sleep(0.5)
    return []


def matches(n, text=None, desc=None, tag=None, contains=None):
    a = n.attrib
    if text is not None and a.get("text") != text: return False
    if desc is not None and a.get("content-desc") != desc: return False
    # A tag may be a path itself.
    if tag is not None and a.get("resource-id", "") != tag and not a.get("resource-id", "").endswith(":id/" + tag): return False
    if contains is not None and contains not in a.get("text", "") and contains not in a.get("content-desc", ""): return False
    return True


def find(seconds=20, **how):
    end = time.time() + seconds
    while True:
        for n in nodes():
            if matches(n, **how): return n
        if time.time() > end: raise AssertionError(f"not on screen: {how}")
        time.sleep(0.4)


def there(**how):
    return any(matches(n, **how) for n in nodes())


def middle(n):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.attrib["bounds"]))
    return (x1 + x2) // 2, (y1 + y2) // 2


def tap(seconds=20, **how):
    x, y = middle(find(seconds, **how))
    shell(f"input tap {x} {y}")
    time.sleep(0.6)


def reveal(tag):
    """Scrolls a row clear of the screen's edges: below them lie Android's own buttons."""
    height = max(int(re.findall(r"\d+", n.attrib["bounds"])[3]) for n in nodes())
    for _ in range(8):
        n = next((n for n in nodes() if matches(n, tag=tag)), None)
        if n is not None and 0.15 * height < middle(n)[1] < 0.9 * height: return
        shell("input swipe 500 1500 500 1000 300"); time.sleep(0.6)
    raise AssertionError(f"cannot scroll to {tag}")


def type_text(text):
    shell("input text " + "'" + text.replace(" ", "%s").replace("'", "'\\''") + "'")


def env():
    return dict(os.environ, TMUX_TMPDIR=f"{LAB}/tmux", HOME=f"{LAB}/home", SHELL="/bin/bash", LANG="C.UTF-8")


def tmux(*args):
    r = subprocess.run(["tmux", "-u", *args], capture_output=True, text=True, env=env(), cwd=f"{LAB}/home")
    return r.stdout.strip()


def lab(action):
    subprocess.run([os.path.join(os.path.dirname(os.path.abspath(__file__)), "lab-sshd.sh"), action, LAB, PORT], check=True)


def until(what, condition, seconds=25):
    end = time.time() + seconds
    while time.time() < end:
        if condition(): return
        time.sleep(0.3)
    raise AssertionError(f"not in time: {what}")


def phone():
    return next((s for s in tmux("list-sessions", "-F", "#{session_name}").splitlines() if "-phone-" in s), "")


def pane():
    return tmux("capture-pane", "-p", "-J", "-t", f"={phone()}:")


def recover():
    """Back to the terminal of the first server, or every step after a failed one fails with it."""
    for _ in range(4):
        if there(tag="new-window") or there(tag="no-session"): return
        if there(text="Studio box") and there(desc="Settings"): tap(text="Studio box"); time.sleep(3); continue
        shell("input keyevent 4"); time.sleep(1.2)
    launch(); time.sleep(2)


def step(name):
    def wrap(f):
        began = time.time()
        trail.append(f"--- {name}")
        if any(r[0] == "FAIL" for r in results[:2]):
            results.append(("FAIL", name, "not tried: the first two steps carry the rest"))
            return
        try:
            f()
            results.append(("ok", name, ""))
        except Exception as e:
            shot(f"FAILED-{len(results):02d}")
            seen = [t for n in nodes() for t in (n.attrib.get("text"), n.attrib.get("content-desc")) if t]
            results.append(("FAIL", name, f"{e}\non screen: {seen[:40]}"))
            # A sheet left open would fail every step after this one.
            if "Close sheet" in seen: shell("input keyevent 4"); time.sleep(0.8)
            if there(tag="to-terminal"): tap(tag="to-terminal")
            recover()
        trail.append(f"{time.time() - BEGAN:6.0f}s  took {time.time() - began:.0f} s")
        with open(f"{OUT}/trail.txt", "w") as t: t.write("\n".join(trail) + "\n")
        print(*results[-1], flush=True)
    return wrap


def launch():
    shell(f"am start -W -n {PKG}/{CODE}.MainActivity")
    time.sleep(1.5)


@step("old app: make a server, a key and trust")
def _():
    # The emulator has a keyboard of its own; with this switch Android shows the one on the screen as well.
    shell("settings put secure show_ime_with_hard_keyboard 1")
    adb("install", "-r", OLD, check=True)
    launch()
    # That button has no name for accessibility: it is the clickable thing low on the right.
    find(contains="No workspaces")
    height = max(int(re.findall(r"\d+", n.attrib["bounds"])[3]) for n in nodes())
    def is_add(n):
        x, y = middle(n)
        return n.attrib.get("clickable") == "true" and x > 700 and 0.75 * height < y < 0.89 * height
    until("the add button", lambda: any(is_add(n) for n in nodes()))
    x, y = middle(next(n for n in nodes() if is_add(n)))
    shell(f"input tap {x} {y}"); time.sleep(1)
    fields = {"Name": "Studio box", "Host": "10.0.2.2", "Port": PORT, "Username": getpass.getuser(), "Default cwd": "/tmp"}
    for label, value in fields.items():
        for _ in range(4):
            if there(text=label): break
            shell("input swipe 500 1500 500 1100 300"); time.sleep(0.5)
        tap(text=label)
        shell("input keyevent 123 " + "67 " * 6)
        type_text(value)
        shell("input keyevent 4"); time.sleep(0.6)
    for _ in range(4):
        if there(text="Generate Ed25519"): break
        shell("input swipe 500 1500 500 900 300"); time.sleep(0.5)
    tap(text="Generate Ed25519")
    line = None
    for _ in range(8):
        line = next((n.attrib["text"] for n in nodes() if n.attrib.get("text", "").startswith("ssh-ed25519 ")), None)
        if line and there(text="Save"): break
        shell("input swipe 500 1500 500 900 300"); time.sleep(0.5)
    assert line, "the old app showed no public key"
    open(f"{LAB}/authorized", "a").write(line + "\n")
    tap(text="Save")
    tap(text="Studio box")
    tap(text="Trust")
    find(contains="Connected: ")
    shot("old-app")


@step("update keeps the server, the key and the trust")
def _():
    tmux("new-session", "-d", "-s", "work", "-x", "170", "-y", "48")
    tmux("new-window", "-d", "-t", "=work:", "-n", "notes")
    adb("install", "-r", NEW, check=True)
    shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    launch()
    find(text="Studio box")
    shot("servers")
    tap(text="Studio box")
    until("joined tmux without any question", lambda: phone().startswith("work-phone-"))
    assert not there(contains="Is this your server"), "asked for trust again"
    time.sleep(1.5)
    shot("terminal")


@step("typing, Ctrl and the special keys reach the shell")
def _():
    tap(tag="terminal")
    until("keyboard", lambda: "mInputShown=true" in shell("dumpsys input_method"))
    type_text("echo hello-$((40+2))")
    shell("input keyevent 66")
    until("typed", lambda: "\nhello-42" in pane())
    shot("keyboard")
    type_text("sleep 100")
    shell("input keyevent 66")
    tap(desc="ctrl")
    type_text("c")
    until("Ctrl+C", lambda: "^C" in pane())
    type_text("cat -v")
    tap(desc="Enter")
    for d in ("Escape", "Shift Tab", "Up"): tap(desc=d)
    tap(desc="Enter")
    until("keys", lambda: re.search(r"\^\[\^\[\[Z\^\[[\[O]A", pane()))
    tap(desc="Control C")
    tap(desc="Hide keyboard")


@step("a message with autocorrection's field is sent whole")
def _():
    tap(desc="Write a message")
    tap(tag="composer")
    type_text("echo from the message field")
    shot("composer")
    tap(desc="Send")
    until("sent", lambda: "\nfrom the message field" in pane())
    tap(desc="Write a message")


@step("windows switch by touch and the computer stays")
def _():
    tap(tag="window:1")
    until("moved", lambda: tmux("display-message", "-p", "-t", f"={phone()}:", "#{window_index}") == "1")
    assert tmux("display-message", "-p", "-t", "=work:", "#{window_index}") == "0"
    tap(tag="window:0")
    until("back", lambda: tmux("display-message", "-p", "-t", f"={phone()}:", "#{window_index}") == "0")


@step("a window splits and the last split closes")
def _():
    panes = lambda: tmux("display-message", "-p", "-t", f"={phone()}:", "#{window_panes}")
    tap(tag="window:0"); tap(text="Split side by side")
    until("two panes", lambda: panes() == "2")
    find(text="Pull the line between two panes to resize them."); shot("split")
    width = lambda: int(tmux("list-panes", "-t", f"={phone()}:", "-F", "#{pane_width}").splitlines()[0])
    before, total = width(), int(tmux("display-message", "-p", "-t", f"={phone()}:", "#{window_width}"))
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", find(tag="terminal").attrib["bounds"]))
    x, y = x1 + int((x2 - x1) * (before + 0.5) / total), (y1 + y2) // 2
    shell(f"input swipe {x} {y} {x + 220} {y} 700")
    until("the line between panes follows the finger", lambda: width() > before + 4)
    time.sleep(1); shot("split-pulled")
    tap(tag="window:0"); tap(text="Close the last split")
    find(contains="The newest pane closes")
    x, y = middle([n for n in nodes() if matches(n, text="Close the last split")][-1])
    shell(f"input tap {x} {y}")
    until("one pane", lambda: panes() == "1")


@step("plus opens an empty shell and the first window is a tap away")
def _():
    before = int(tmux("display-message", "-p", "-t", "=work:", "#{session_windows}"))
    tap(tag="new-window"); find(text="Start claude"); shot("new-window")
    tap(text="Empty shell")
    until("one more", lambda: int(tmux("display-message", "-p", "-t", "=work:", "#{session_windows}")) == before + 1)
    time.sleep(3.5); shot("tabs")
    tap(tag="window:0")
    until("back", lambda: tmux("display-message", "-p", "-t", f"={phone()}:", "#{window_index}") == "0")


@step("holding plus only offers, and a saved command waits under plus")
def _():
    count = lambda: int(tmux("display-message", "-p", "-t", "=work:", "#{session_windows}"))
    before = count()
    x, y = middle(find(tag="new-window")); shell(f"input swipe {x} {y} {x} {y} 1200")
    find(text="Start claude"); shot("held-plus"); time.sleep(3)
    assert count() == before, "holding started something"
    tap(text="Empty shell")
    until("the offered shell", lambda: count() == before + 1)
    time.sleep(3.5)
    tap(desc="More"); time.sleep(0.6); shot("menu"); tap(tag="commands"); tap(tag="add-command")
    tap(text="Name"); type_text("Say hi"); tap(text="Command"); type_text("echo hi-$((40+2))")
    shell("input keyevent 4"); time.sleep(0.8); tap(text="Save"); find(text="Say hi"); shot("commands")
    shell("input keyevent 4"); time.sleep(0.8)
    tap(tag="new-window"); tap(text="Say hi")
    until("typed in a new window", lambda: count() == before + 2 and "echo hi-" in pane()); time.sleep(1)
    assert "hi-42" not in pane(), "it ran by itself"
    time.sleep(3)
    for _ in range(2): tmux("kill-window", "-t", "=work:{end}")
    until("cleaned", lambda: count() == before); time.sleep(3.5)
    # A tap on the open tab would bring its menu up.
    if tmux("display-message", "-p", "-t", f"={phone()}:", "#{window_index}") != "0": tap(tag="window:0")


@step("tmux typed inside tmux is explained")
def _():
    tap(tag="terminal"); type_text("tmux attach"); shell("input keyevent 66")
    find(tag="nested"); time.sleep(1); shot("typed-tmux")
    shell("input keyevent 4"); time.sleep(1)
    if there(tag="nested"): shell("input keyevent 4"); time.sleep(1)
    if there(desc="Hide keyboard"): tap(desc="Hide keyboard")


@step("another session waits under plus, opens as a tab, closes without ending, and stops only when told to")
def _():
    names = lambda: tmux("list-sessions", "-F", "#{session_name}").splitlines()
    tmux("new-session", "-d", "-s", "desk")
    time.sleep(4)
    assert not there(tag="tab:desk"), "it became a tab by itself"
    tap(tag="new-window"); time.sleep(1); shot("plus-running"); tap(tag="join:desk")
    until("opened", lambda: phone().startswith("desk-phone-"))
    time.sleep(4); find(tag="tab:work"); shot("two-sessions")
    tap(tag="title"); time.sleep(1); shot("sessions"); tap(tag="session-menu:desk"); time.sleep(0.8); shot("session-menu"); tap(tag="close-tab")
    until("back at work", lambda: phone().startswith("work-phone-"))
    time.sleep(4)
    if there(contains="Close sheet"): shell("input keyevent 4"); time.sleep(0.8)
    assert not there(tag="tab:desk") and "desk" in names(), "closing a tab must only close the tab"
    tap(tag="new-window"); time.sleep(1); tap(tag="join:desk")
    until("opened again", lambda: phone().startswith("desk-phone-"))
    time.sleep(4)
    tap(tag="window:0")
    tap(text="Stop session desk on the server"); tap(text="Stop")
    until("stopped, and back at work", lambda: "desk" not in names() and phone().startswith("work-phone-"))
    assert "work" in names()
    time.sleep(3.5)


@step("a tmux on another socket is found, joined and left again")
def _():
    socket = f"{LAB}/other.sock"
    at = lambda *a: tmux("-S", socket, *a)
    at("new-session", "-d", "-s", "spare", "-x", "90", "-y", "30")
    try:
        tap(tag="title"); find(tag="looked"); reveal("elsewhere:spare"); shot("elsewhere"); tap(tag="elsewhere:spare")
        until("joined there", lambda: "spare-phone-" in at("list-sessions", "-F", "#{session_name}"))
        time.sleep(2); tap(tag="terminal"); type_text("echo there"); shell("input keyevent 66"); tap(desc="Hide keyboard")
        until("typed there", lambda: "\nthere" in at("capture-pane", "-p", "-t", "=spare:"))
        tap(tag="title"); find(tag="looked"); reveal("elsewhere:work"); tap(tag="elsewhere:work")
        until("back", lambda: phone().startswith("work-phone-") and "phone" not in at("list-sessions", "-F", "#{session_name}"))
        time.sleep(3.5)
    finally:
        at("kill-server")


@step("a drag scrolls tmux back and the button returns")
def _():
    tap(tag="terminal"); type_text("seq 1 400"); shell("input keyevent 66"); time.sleep(1)
    tap(desc="Hide keyboard")
    x, y = middle(find(tag="terminal"))
    shell(f"input swipe {x} {y - 300} {x} {y + 500} 250")
    until("in history", lambda: tmux("display-message", "-p", "-t", f"={phone()}:", "#{pane_in_mode}") == "1")
    time.sleep(1.2)
    shot("scrolled")
    tap(tag="live")
    until("live", lambda: tmux("display-message", "-p", "-t", f"={phone()}:", "#{pane_in_mode}") == "0")


@step("text is selected and copied by touch")
def _():
    tap(tag="terminal"); type_text("clear; echo copyme-please"); shell("input keyevent 66"); time.sleep(1)
    tap(desc="Hide keyboard"); time.sleep(0.8)
    n = find(tag="terminal")
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.attrib["bounds"]))
    rows = int(tmux("display-message", "-p", "-t", f"={phone()}:", "#{window_height}"))
    y = y1 + int((y2 - y1) / rows * 0.5)
    shell(f"input swipe {x1 + 60} {y} {x1 + 60} {y} 900"); time.sleep(0.8)
    shot("selection")
    tap(tag="copy-selection"); time.sleep(0.5)
    tap(tag="terminal"); time.sleep(0.8)
    before = pane().strip()
    tap(desc="Paste")
    until("pasted", lambda: len(pane().strip()) > len(before))
    shell("input keyevent 66")
    tap(desc="Control C"); tap(desc="Hide keyboard")


@step("a tap opens a link of an agent, and asks first when the words hide the address")
def _():
    # Marked the way Claude Code marks them (OSC 8), one of them longer than the screen is wide, and one plain.
    long = "https://git.example.com/shop/pull/12/files?w=1&expand=everything&and=more"
    mark = lambda url, text: f"\\033]8;;{url}\\007{text}\\033]8;;\\007"
    with open(f"{LAB}/home/links.sh", "w") as f:
        f.write(f"clear; printf '{mark('https://docs.example.com/x', 'Documentation')}\\n{mark(long, long)}\\nhttps://plain.example.com/a.\\nhttp://localhost:5173/\\n'\n")
    tap(tag="terminal"); type_text("bash ~/links.sh"); shell("input keyevent 66"); tap(desc="Hide keyboard")
    until("written", lambda: "localhost:5173" in pane()); time.sleep(1.5); shot("links")
    def touch(word):
        """Rows as tmux has them on the phone, so a wrapped address counts as two."""
        rows = tmux("capture-pane", "-p", "-t", f"={phone()}:").splitlines()
        row = next(i for i, r in enumerate(rows) if word in r)
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", find(tag="terminal").attrib["bounds"]))
        wide, high = map(int, tmux("display-message", "-p", "-t", f"={phone()}:", "#{window_width} #{window_height}").split())
        x, y = x1 + int((x2 - x1) * (rows[row].index(word) + len(word) / 2) / wide), y1 + int((y2 - y1) * (row + 0.5) / high)
        shell("logcat -c"); shell(f"input tap {x} {y}"); time.sleep(1.5)
    asked = lambda host: re.search(r"START .*android.intent.action.VIEW.*" + re.escape(host), shell("logcat -d -s ActivityTaskManager:I")) is not None
    def back():
        launch(); find(tag="terminal")
    touch("plain.example"); assert asked("plain.example.com"), "a plain address did not open"; back()
    touch("git.example"); assert asked("git.example.com"), "a marked address did not open"; back()
    touch("Documentation"); assert not asked("docs.example.com"), "it opened unasked"
    find(tag="link-host"); shot("link-sheet"); shell("logcat -c"); tap(tag="link-open"); time.sleep(1)
    assert asked("docs.example.com"), "the sheet did not open it"; back()
    touch("localhost"); find(contains="means the server itself"); assert not there(tag="link-open"); shot("link-server")
    shell("input keyevent 4"); time.sleep(0.8)
    assert "mInputShown=true" not in shell("dumpsys input_method"), "a tap on a link brought the keyboard up"


@step("shortcuts of a real keyboard: next window, larger text")
def _():
    index = lambda: tmux("display-message", "-p", "-t", f"={phone()}:", "#{window_index}")
    height = lambda: int(tmux("display-message", "-p", "-t", f"={phone()}:", "#{client_height}"))
    tap(tag="window:0") if index() != "0" else None
    tap(tag="terminal"); time.sleep(1); shot("typing-tip")
    if there(tag="typing-tip"): tap(desc="Close")
    shell("input keycombination 113 61")
    until("next window", lambda: index() != "0")
    shell("input keycombination 113 59 61")
    until("and back", lambda: index() == "0")
    before = height()
    shell("input keycombination 113 70"); shell("input keycombination 113 70")
    until("larger", lambda: height() < before)
    shell("input keycombination 113 69"); shell("input keycombination 113 69")
    until("as before", lambda: height() == before)
    shell("input keycombination 113 59 39"); find(text="Next window"); shot("shortcuts"); tap(text="OK")
    tap(desc="Hide keyboard")


@step("with a real keyboard only, nothing covers the terminal and no tap is needed")
def _():
    def only_the_real_one(yes):
        shell("input keyevent 3"); time.sleep(1)
        shell(f"settings put secure show_ime_with_hard_keyboard {0 if yes else 1}"); launch()
    only_the_real_one(True)
    try:
        find(tag="keyboard-strip")
        assert not there(desc="Escape"), "the key rows are still there"
        type_text("echo untapped-$((40+2))"); shell("input keyevent 66")
        until("typed", lambda: "\nuntapped-42" in pane()); shot("keyboard-strip")
    finally: only_the_real_one(False)
    find(desc="Escape")


@step("a key of one's own is made and pressed")
def _():
    def along_the_row(**how):
        for _ in range(8):
            if there(**how): return
            _, y = middle(find(desc="Write a message")); shell(f"input swipe 450 {y} 80 {y} 300"); time.sleep(0.6)
        raise AssertionError(f"not in the row: {how}")
    along_the_row(desc="Choose keys"); tap(desc="Choose keys")
    find(text="In the second row"); reveal("own-key"); tap(tag="own-key"); time.sleep(0.8)
    # The switch above the field has the same words.
    x, y = middle([n for n in nodes() if matches(n, text="Presses keys")][-1]); shell(f"input tap {x} {y}"); time.sleep(0.6)
    type_text("Ctrl+A Ctrl+K"); shell("input keyevent 4"); time.sleep(0.6)
    tap(text="What stands on the key"); type_text("wipe"); shell("input keyevent 4"); time.sleep(0.6)
    shot("own-key"); tap(text="Save"); time.sleep(0.6)
    shot("keys"); shell("input keyevent 4"); find(tag="terminal")
    tap(tag="terminal"); type_text("rubbish"); until("typed", lambda: pane().rstrip().endswith("rubbish"))
    along_the_row(desc="Ctrl+A Ctrl+K"); tap(desc="Ctrl+A Ctrl+K")
    until("pressed", lambda: "rubbish" not in pane().rstrip().splitlines()[-1])
    tap(desc="Hide keyboard")


@step("an agent that stops is announced and a tap opens its window")
def _():
    shown = lambda: "An agent stopped working" in shell("dumpsys notification --noredact")
    tmux("new-session", "-d", "-s", "agent")
    title = lambda t: tmux("select-pane", "-t", "=agent:", "-T", t)
    title("\u2802 Fix it")
    shell("input keyevent 4"); time.sleep(1); tap(desc="Settings")
    reveal("alerts"); tap(tag="alerts"); time.sleep(1); shot("alert-switch")
    shell("input keyevent 4"); time.sleep(0.8); tap(text="Studio box"); find(tag="terminal"); time.sleep(5)
    shell("input keyevent 3"); time.sleep(2); title("\u2733 Fix it")
    until("announced", shown, 60)
    assert "Fix it" not in shell("dumpsys notification --noredact"), "the notification tells the window's title"
    shell("cmd statusbar expand-notifications"); time.sleep(1.5); shot("alert")
    tap(contains="An agent stopped working")
    until("its window is open", lambda: phone().startswith("agent-phone-"))
    until("gone when looked at", lambda: not shown())
    tap(tag="title"); time.sleep(1); tap(tag="session:work")
    until("back at work", lambda: phone().startswith("work-phone-"))
    tmux("kill-session", "-t", "=agent"); time.sleep(4)


@step("in the layout for a real keyboard only, changing sessions and coming back types nothing")
def _():
    prompt = lambda: (tmux("capture-pane", "-p", "-t", "=work:0").splitlines() or [""])[-1]
    shell("settings put secure show_ime_with_hard_keyboard 0"); shell("input keyevent 3"); time.sleep(1); launch()
    try:
        find(tag="keyboard-strip")
        # A field with a folder in it had the keyboard's attention before the letters appeared.
        tap(tag="new-window"); time.sleep(1); shell("input keyevent 4"); time.sleep(1)
        before = prompt()
        tmux("new-session", "-d", "-s", "other"); time.sleep(4)
        for turn in range(3):
            for name in ("other", "work"):
                tap(tag="title"); time.sleep(1); tap(tag=f"session:{name}")
                until(f"at {name}", lambda: phone().startswith(f"{name}-phone-")); time.sleep(2)
                assert prompt() == before, f"typed by itself on the way to {name}, turn {turn}: {prompt()!r}"
            shell("input keyevent 4"); time.sleep(1); tap(text="Studio box"); find(tag="terminal"); time.sleep(2)
            shell("input keyevent 3"); time.sleep(2); launch(); time.sleep(2)
            assert prompt() == before, f"typed by itself after leaving the app, turn {turn}: {prompt()!r}"
        left = tmux("capture-pane", "-p", "-t", "=other:").splitlines()
        assert left and left[-1].endswith("$"), f"typed by itself in the other session: {left[-1:]}"
    finally:
        shell("settings put secure show_ime_with_hard_keyboard 1"); shell("input keyevent 3"); time.sleep(1); launch()
        tmux("kill-session", "-t", "=other"); time.sleep(4)


def stand_in_agent(*commands):
    """A program that tmux calls claude: asks about one command after another and writes down every key it gets."""
    rule = "\u2500" * 40
    for i, c in enumerate(commands):
        with open(f"{LAB}/home/ask-{i}", "w") as f:
            f.write(f"\u25cf Bash({c})\n  \u23bf  Waiting\u2026\n\n{rule}\n Bash command\n   {c}\n\n Do you want to proceed?\n"
                    " \u276f 1. Yes\n   2. Yes, and don't ask again\n   3. No\n\n Esc to cancel \u00b7 Tab to amend\n")
    with open(f"{LAB}/home/agent.sh", "w") as f:
        f.write("stty -echo; i=0\nwhile [ -f ~/ask-$i ]; do printf '\\033[2J\\033[H'; cat ~/ask-$i; IFS= read -rsn1 k; echo \"$i $k\" >> ~/keys; i=$((i+1)); done\n"
                "printf '\\033[2J\\033[H\\342\\217\\272 All tests pass, so the import can go to the server now.\\n'; sleep 600\n")
    if os.path.exists(f"{LAB}/home/keys"): os.remove(f"{LAB}/home/keys")
    tmux("new-window", "-n", "asks", "-t", f"={phone()}:", "exec bash -c 'exec -a claude bash ~/agent.sh'")


def agent_got():
    try:
        with open(f"{LAB}/home/keys") as f: return f.read().strip()
    except FileNotFoundError: return ""


@step("an agent's question is answered with a button, and a late tap answers nothing")
def _():
    stand_in_agent("make test", "rm -r build", "make install")
    find(tag="answer:3"); time.sleep(2); shot("agent-asks")
    tap(tag="answer:3")
    until("answered", lambda: agent_got() == "0 3")
    until("the next question is there", lambda: "rm -r build" in pane()); find(tag="answer:1"); time.sleep(3)
    x, y = middle(find(tag="answer:1"))
    tmux("send-keys", "-t", f"={phone()}:", "3"); shell(f"input tap {x} {y}"); time.sleep(2)
    assert agent_got() == "0 3\n1 3", f"the late tap answered: {agent_got()}"
    shot("agent-late")
    shell("input keyevent 4"); time.sleep(1); find(contains="waits for you"); shot("agent-servers")
    tap(text="Studio box"); find(tag="answer:1"); tap(tag="answers-away"); time.sleep(3)
    assert not there(tag="answer:1"), "the buttons came back"
    tmux("send-keys", "-t", f"={phone()}:", "1"); time.sleep(2)
    tap(desc="More"); tap(tag="read-text"); find(contains="All tests pass"); find(text="Easy to read"); shot("agent-text")
    # In a window of its own Android shows no tags, only words.
    tap(text="As in the terminal"); time.sleep(1.5); tap(desc="Back"); find(tag="new-window")
    tmux("kill-window", "-t", f"={phone()}:asks"); time.sleep(3)


@step("the tab that needs the person comes first, and tmux keeps its order")
def _():
    numbers = lambda: tmux("list-windows", "-t", f"={phone()}:", "-F", "#{window_index} #{window_name}")
    tmux("new-window", "-d", "-n", "quiet", "-t", f"={phone()}:", "sleep 600")
    stand_in_agent("make test")
    tmux("select-window", "-t", f"={phone()}:quiet"); before = numbers()
    left = lambda n: int(re.findall(r"\d+", find(tag=n).attrib["bounds"])[0])
    index = {l.split()[1]: l.split()[0] for l in before.splitlines()}
    asks = f"window:{index['asks']}"
    try:
        # The row is longer than the screen, so it is compared with a tab that stood first until now.
        until("it came first", lambda: left(asks) < left("window:0")); shot("tabs-first")
        assert numbers() == before, "tmux was changed"
        tap(tag=asks); find(tag="answer:1")
    finally:
        # Whatever is typed later would go to a program that only sleeps.
        for name in ("asks", "quiet"): tmux("kill-window", "-t", f"=work:{name}")
        tmux("select-window", "-t", f"={phone()}:0"); time.sleep(4)


@step("the size follows rotation")
def _():
    size = lambda: tmux("display-message", "-p", "-t", f"={phone()}:", "#{client_width}x#{client_height}")
    portrait = size()
    shell("settings put system accelerometer_rotation 0; settings put system user_rotation 1")
    until("wider", lambda: size() != portrait and int(size().split("x")[0]) > int(portrait.split("x")[0]))
    time.sleep(1)
    shot("landscape")
    shell("settings put system user_rotation 0")
    until("back", lambda: size() == portrait)


@step("a drop is survived and the same session returns")
def _():
    tap(tag="terminal"); type_text("echo before-drop"); shell("input keyevent 66")
    tap(desc="Hide keyboard")
    lab("down")
    try:
        find(contains="onnect", tag=None); time.sleep(3)
        shot("reconnecting")
    finally: lab("start")
    until("back by itself", lambda: phone() != "" and tmux("display-message", "-p", "-t", f"={phone()}:", "#{session_attached}") == "1", 70)
    assert "before-drop" in pane()


@step("flight mode and back")
def _():
    shell("cmd connectivity airplane-mode enable")
    try:
        find(30, contains="No network")
        shot("no-network")
    finally: shell("cmd connectivity airplane-mode disable")
    until("back", lambda: not there(contains="No network"), 60)
    until("works", lambda: tmux("display-message", "-p", "-t", f"={phone()}:", "#{session_attached}") == "1", 40)


@step("screen off, another app and Doze do not end it")
def _():
    shell("input keyevent 3; input keyevent 26"); time.sleep(2)
    shell("dumpsys battery unplug; dumpsys deviceidle force-idle"); time.sleep(75)
    alive = shell(f"pidof {PKG}").strip()
    shell("dumpsys deviceidle unforce; dumpsys battery reset; input keyevent 224; wm dismiss-keyguard"); time.sleep(1)
    assert alive, "the process was gone"
    assert "ConnectionService" in shell("dumpsys activity services " + PKG)
    launch()
    tap(tag="terminal"); type_text("echo after-doze"); shell("input keyevent 66")
    until("still works", lambda: "\nafter-doze" in pane(), 30)
    tap(desc="Hide keyboard")


def demo_repository():
    """A small repository with a change nobody committed, and the terminal standing in it."""
    subprocess.run(["bash", "-c", """
        rm -rf ~/shop; mkdir ~/shop && cd ~/shop && git init -q -b main . && git config user.name 'Eva Example' && git config user.email eva@example.com
        printf 'one\\ntwo\\nthree\\n' > notes.txt; echo hidden > .env; git add -A; git commit -qm 'Start the shop'; printf 'one\\nTWO\\nthree\\n' > notes.txt; echo new > plan.txt
    """], env=env(), check=True)
    tap(tag="terminal"); type_text("clear; cd ~/shop"); shell("input keyevent 66"); tap(desc="Hide keyboard")
    until("in the folder", lambda: tmux("display-message", "-p", "-t", f"={phone()}:", "#{pane_current_path}").endswith("/shop"))
    # The app asks tmux for its windows every three seconds.
    time.sleep(4)


@step("a folder is found by a part of its name, chosen by touch and opened")
def _():
    sites = f"{LAB}/home/sites"
    os.makedirs(f"{sites}/quietshop/docs", exist_ok=True)
    before = len(tmux("list-windows", "-t", "=work").splitlines())
    tap(tag="new-window"); tap(tag="path"); type_text("quietsh")
    find(tag=f"suggest:{sites}/quietshop"); shot("path-suggested")
    # The keyboard is open here, as it is in no other test: neither the choice nor the button may lie under it.
    tap(tag=f"suggest:{sites}/quietshop"); find(tag=f"suggest:{sites}/quietshop/docs"); find(tag="empty-shell")
    tap(tag="path-pick"); find(tag="entry:docs"); shot("folder-picker")
    tap(tag="entry:docs"); find(contains="No folders in here"); tap(tag="pick-this")
    find(tag="empty-shell"); shot("path-chosen"); tap(tag="empty-shell")
    until("a window there", lambda: f"{sites}/quietshop/docs" in tmux("list-windows", "-t", "=work", "-F", "#{pane_current_path}"))
    tmux("kill-window", "-t", "=work:$")
    until("closed again", lambda: len(tmux("list-windows", "-t", "=work").splitlines()) == before)


@step("files open where the terminal stands, and one tap leads back")
def _():
    demo_repository()
    tap(desc="More"); time.sleep(0.6); tap(tag="files")
    find(tag="entry:notes.txt"); find(tag="folder-changes"); time.sleep(0.5); shot("files")
    assert not there(tag="entry:.env"), "hidden files are shown unasked"
    tap(tag="entry:notes.txt"); find(tag="text"); find(contains="TWO"); shot("file-text")
    shell("input keyevent 4"); time.sleep(0.8)
    tap(tag="more:plan.txt"); tap(tag="save")
    end = time.time() + 30
    while not (there(text="SAVE") or there(text="Save")) and time.time() < end: time.sleep(0.5)
    tap(text="SAVE") if there(text="SAVE") else tap(text="Save")
    find(30, text="1 file saved"); shot("file-saved")
    tap(tag="to-terminal"); find(tag="terminal")


@step("a tap copies a file's name, and folders say what they hold")
def _():
    sites = f"{LAB}/home/sites"
    os.makedirs(f"{sites}/quietshop", exist_ok=True)
    with open(f"{sites}/quietshop/film.bin", "wb") as f: f.write(b"x" * 9_000_000)
    tmux("new-window", "-t", f"={phone()}:", "-c", sites)
    until("there", lambda: tmux("display-message", "-p", "-t", f"={phone()}:", "#{pane_current_path}") == sites)
    time.sleep(4); tap(desc="More"); time.sleep(0.6); tap(tag="files")
    find(tag="entry:quietshop"); find(contains="8.6 MB"); shot("folder-sizes")
    tap(tag="copy:quietshop"); find(contains="Copied: quietshop"); shot("name-copied")
    tap(tag="to-terminal")
    tmux("kill-window", "-t", f"={phone()}:"); tmux("select-window", "-t", f"={phone()}:0"); time.sleep(4)


@step("changes nobody committed are read without touching the repository")
def _():
    shop = f"{LAB}/home/shop"
    index = os.stat(f"{shop}/.git/index").st_mtime_ns
    tap(desc="More"); time.sleep(0.6); tap(tag="changes")
    find(tag="changed:notes.txt"); find(tag="changed:plan.txt"); find(text="Start the shop"); shot("changes")
    tap(tag="changed:notes.txt"); find(tag="diff"); find(text="TWO"); find(text="two"); shot("diff")
    tap(tag="next"); find(text="2 of 2"); find(text="new")
    assert os.stat(f"{shop}/.git/index").st_mtime_ns == index, "the index was written"
    assert not os.path.exists(f"{shop}/.git/index.lock")
    tap(tag="to-terminal"); find(tag="terminal")



@step("what an agent made lands in the drawer; a page in it runs nothing and asks nobody")
def _():
    import http.server, threading
    heard = []
    class Ear(http.server.BaseHTTPRequestHandler):
        def do_GET(self): heard.append(self.path); self.send_response(204); self.end_headers()
        def log_message(self, *a): pass
    ear = http.server.ThreadingHTTPServer(("0.0.0.0", 0), Ear)
    threading.Thread(target=ear.serve_forever, daemon=True).start()
    made = f"{LAB}/home/made"; os.makedirs(made, exist_ok=True)
    base = f"http://10.0.2.2:{ear.server_address[1]}"
    with open(f"{made}/report.html", "w") as f:
        f.write(f"<h1 id=a>Report of December</h1><script>document.getElementById('a').textContent='SCRIPT RAN'; new Image().src='{base}/script'</script>"
                f"<img src='{base}/img'><link rel=stylesheet href='{base}/css'><iframe src='{base}/frame'></iframe><meta http-equiv=refresh content='0;url={base}/refresh'>")
    with open(f"{made}/plan.md", "w") as f: f.write("# Plan\n\nCheck the **import**.\n")
    with open(f"{made}/said", "w") as f: f.write("\u25cf Made made/report.html and made/plan.md\n")
    time.sleep(2.5)
    tmux("new-window", "-t", f"={phone()}:", "-n", "Agent", "-c", f"{LAB}/home", "bash -c 'clear; cat made/said; exec -a claude sleep 900'")
    try:
        find(seconds=40, contains="new things"); shot("drawer-landed")
        tap(tag="drawer"); find(tag="thing:report.html"); time.sleep(1); shot("drawer")
        tap(tag="thing:plan.md"); find(tag="markdown"); find(contains="Check the import"); shot("drawer-markdown")
        shell("input keyevent 4"); time.sleep(0.8)
        tap(tag="thing:report.html"); find(contains="Report of December"); time.sleep(4); shot("drawer-page")
        assert not there(contains="SCRIPT RAN"), "the page ran a script"
        assert not heard, f"the page asked for {heard}"
        # The ear itself works, or the silence says nothing.
        shell(f"echo -e 'GET /known HTTP/1.0\\r\\n\\r' | nc -w 2 10.0.2.2 {ear.server_address[1]}")
        assert heard == ["/known"], f"the test cannot hear: {heard}"
        shell("input keyevent 4"); time.sleep(0.8)
        tap(tag="more:plan.md"); tap(tag="thing-comment"); tap(text="What should the agent change?"); type_text("shorter please"); time.sleep(0.5)
        shell("input keyevent 4"); time.sleep(0.6)
        tap(text="Write it"); find(contains="shorter please"); time.sleep(1); shot("drawer-comment")
        assert "shorter" not in pane(), "sent by itself"
        # Takes the message away again and closes its field.
        n = find(tag="composer"); x, y = middle(n); shell(f"input tap {x} {y}"); shell("input keyevent 123"); shell("input keyevent " + " ".join(["67"] * 120)); time.sleep(0.5)
        tap(desc="Write a message")
    finally:
        ear.shutdown(); tmux("kill-window", "-t", "=work:Agent"); time.sleep(1)


@step("a file for the agent is uploaded and its path is typed, not sent")
def _():
    folder = f"/tmp/sshpal-{os.getuid()}"
    source = f"{OUT}/diff.png" if os.path.exists(f"{OUT}/diff.png") else f"{OUT}/terminal.png"
    adb("push", source, "/sdcard/Download/sshpal-shot.png", check=True)
    tap(tag="terminal"); type_text("clear"); shell("input keyevent 66"); tap(desc="Hide keyboard")
    tap(desc="More"); time.sleep(0.6); tap(tag="attach-menu"); shot("attach")
    tap(tag="pick-files")
    until("the file is listed", lambda: any(n.attrib.get("text", "").startswith("sshpal-shot") for n in nodes()), 30)
    x, y = middle(next(n for n in nodes() if n.attrib.get("text", "").startswith("sshpal-shot")))
    shell(f"input tap {x} {y}")
    until("typed", lambda: f"{folder}/sshpal-shot.png" in pane(), 30)
    shot("attached")
    assert os.stat(folder).st_mode & 0o777 == 0o700, "others can look into the folder"
    with open(source, "rb") as a, open(f"{folder}/sshpal-shot.png", "rb") as b: assert a.read() == b.read()
    assert not os.path.exists(f"{LAB}/home/shop/sshpal-shot.png")
    # Ctrl+U: the next steps want an empty line.
    tmux("send-keys", "-t", f"={phone()}:", "C-u")


def to_monitor():
    if there(tag="monitor"): return
    x, y = middle(next(n for n in nodes() if n.attrib.get("content-desc", "").startswith("Monitor"))); shell(f"input tap {x} {y}")
    find(tag="monitor"); time.sleep(5)
    assert "mInputShown=true" not in shell("dumpsys input_method"), "the keyboard lies over the monitor"


@step("the monitor reads the machine, and no keyboard covers it")
def _():
    # Left with the keyboard open, as it happens while typing.
    tap(tag="terminal"); time.sleep(1.5)
    to_monitor()
    find(text="Memory"); time.sleep(14)
    shot("monitor")
    for _ in range(4):
        if there(tag="measure:cpu"): break
        shell("input swipe 500 1500 500 1000 300"); time.sleep(0.5)
    tap(tag="measure:cpu"); find(tag="chart"); time.sleep(8)
    find(contains="Low "); shot("chart")
    tap(tag="measure:cpu")
    for _ in range(3): shell("input swipe 500 900 500 1700 300"); time.sleep(0.4)


@step("the monitor names the services that matter and watches them when told to")
def _():
    to_monitor()
    reveal("watch-all"); find(contains="Found on this server"); shot("services-found")
    tap(tag="watch-all")
    until("decided", lambda: not there(tag="watch-all")); shot("services-watched")
    for _ in range(8): shell("input swipe 500 700 500 1700 200"); time.sleep(0.3)


@step("a check from a template and one of one's own")
def _():
    to_monitor()
    tap(tag="add-check")
    tap(text="Linux server")
    tap(tag="add")
    find(tag="check:Linux", seconds=30); time.sleep(4)
    tap(tag="add-check")
    for _ in range(5):
        if there(text="Your own check"): break
        shell("input swipe 500 1500 500 700 300"); time.sleep(0.4)
    tap(text="Your own check")
    tap(tag="check-name"); type_text("Answer"); shell("input keyevent 4"); time.sleep(0.5)
    tap(tag="check-command"); type_text("echo sad; exit 3"); shell("input keyevent 4"); time.sleep(0.5)
    for _ in range(6):
        if there(tag="try"): break
        shell("input swipe 500 1500 500 800 300"); time.sleep(0.4)
    tap(tag="try"); find(contains="Answer: sad")
    shot("own-check")
    tap(tag="save")
    for _ in range(6):
        if there(text="Answer"): break
        shell("input swipe 500 900 500 1700 300"); time.sleep(0.6)
    find(text="Answer")
    shot("monitor-problem")


@step("a monitor's action is typed and not run")
def _():
    to_monitor()
    subprocess.run(["sudo", "systemd-run", "--unit=sshpal-demo", "false"], capture_output=True); time.sleep(7)
    for _ in range(8):
        if there(contains="sshpal-demo"): break
        shell("input swipe 500 900 500 1700 300"); time.sleep(0.6)
    tap(text="sshpal-demo.service")
    tap(text="Restart")
    until("typed", lambda: "systemctl restart sshpal-demo" in pane())
    time.sleep(1)
    shot("typed-not-run")
    assert pane().strip().endswith("systemctl restart sshpal-demo.service"), "something ran"


def stand_in_docker():
    """The lab server's shells find a docker that only talks; see stand-in-docker.py."""
    here = f"{LAB}/bin"; os.makedirs(here, exist_ok=True)
    target = f"{here}/docker"
    with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "stand-in-docker.py")) as a, open(target, "w") as b: b.write(a.read())
    os.chmod(target, 0o755)
    with open(f"{LAB}/home/.bashrc", "a") as f: f.write(f"PATH={here}:$PATH\n")


@step("network and disks have charts, containers their state, and Stop is only typed")
def _():
    stand_in_docker()
    nodes_ = [n for n in nodes() if n.attrib.get("content-desc", "").startswith("Monitor")]
    x, y = middle(nodes_[0]); shell(f"input tap {x} {y}")
    # Containers are read every 15 seconds.
    find(contains="Restarts again and again", seconds=40)
    reveal("measure:network"); tap(tag="measure:network")
    # The chart opens under its row, perhaps below the screen's edge.
    find(text="Received"); shell("input swipe 500 1500 500 900 300"); time.sleep(8); find(contains="Low "); shot("network")
    tap(tag="measure:network")
    for _ in range(3):
        if there(tag="container:shop-db-1"): break
        shell("input swipe 500 1500 500 700 300"); time.sleep(0.6)
    reveal("container:shop-db-1"); find(contains="GB", seconds=25)
    tap(tag="container:shop-db-1"); shot("container")
    reveal("container-log"); tap(tag="container-log"); find(contains="could not reach the mail server"); shot("container-log")
    for _ in range(6):
        if there(text="Stop"): break
        shell("input swipe 500 900 500 1300 300"); time.sleep(0.6)
    tap(text="Stop")
    until("typed", lambda: "docker stop shop-db-1" in pane())
    time.sleep(1)
    assert pane().strip().endswith("docker stop shop-db-1"), "something ran"


@step("servers go into a file with a password and come back from it")
def _():
    for _ in range(3):
        if there(desc="Settings"): break
        shell("input keyevent 4"); time.sleep(0.8)
    tap(desc="Settings")
    reveal("transfer-bring")
    shot("settings")
    tap(tag="transfer-save")
    tap(text="Password"); type_text("correct-horse")
    tap(text="The same password again"); type_text("correct-horse")
    shell("input keyevent 4"); time.sleep(0.6)
    shot("transfer-password")
    tap(text="Save")
    # Android's own file dialog.
    end = time.time() + 30
    while not (there(text="SAVE") or there(text="Save")) and time.time() < end: time.sleep(0.5)
    shot("file-dialog")
    tap(text="SAVE") if there(text="SAVE") else tap(text="Save")
    find(30, text="1 server saved"); tap(text="OK")
    tap(tag="transfer-bring")
    # The name itself; the button beside it, which speaks the name too, only shows a preview.
    until("the file is listed", lambda: any(n.attrib.get("text", "").startswith("vpsbuddy-servers") for n in nodes()), 30)
    x, y = middle(next(n for n in nodes() if n.attrib.get("text", "").startswith("vpsbuddy-servers")))
    shell(f"input tap {x} {y}"); time.sleep(1)
    tap(text="Password"); type_text("wrong-horse"); shell("input keyevent 4"); time.sleep(0.5)
    tap(text="Bring them"); find(30, contains="does not open the file")
    tap(text="Password"); type_text("correct-horse"); shell("input keyevent 4"); time.sleep(0.5)
    tap(text="Bring them"); find(30, text="0 servers added"); find(contains="was here already")
    shot("transfer-done"); tap(text="OK")
    reveal("read-Privacy")
    tap(tag="read-Privacy"); find(contains="collects nothing about you"); shell("input keyevent 4"); time.sleep(0.6)
    reveal("read-Licences")
    tap(tag="read-Licences"); find(contains="Thank you"); shell("input keyevent 4"); time.sleep(0.6)
    shell("input keyevent 4"); time.sleep(0.6)
    tap(text="Studio box"); find(tag="terminal")


@step("with a PIN the app locks")
def _():
    shell("locksettings set-pin 1234"); shell(f"am force-stop {PKG}")
    launch(); time.sleep(2)
    assert not there(tag="terminal"), "the terminal is visible before unlocking"
    # No picture: Android gives none while its PIN dialog is open (README).
    type_text("1234"); shell("input keyevent 66"); time.sleep(2)
    find(30, tag="terminal")
    shell("locksettings clear --old 1234")


@step("leaving ends only the phone's own session")
def _():
    until("joined again", lambda: phone() != "")
    tap(desc="More")
    for _ in range(4):
        if there(text="Disconnect"): break
        shell("input swipe 500 1600 500 1000 300"); time.sleep(0.4)
    tap(text="Disconnect")
    until("gone", lambda: phone() == "")
    assert tmux("list-sessions", "-F", "#{session_name}") == "work"
    assert int(tmux("display-message", "-p", "-t", "=work:", "#{session_windows}")) >= 2


@step("without a session the app says so and starts one when asked")
def _():
    tmux("kill-server")
    launch(); tap(text="Studio box")
    find(tag="no-session"); time.sleep(1); shot("no-session")
    assert phone() == "", "a session was made unasked"
    tap(tag="empty-shell")
    until("started", lambda: phone().startswith("main-phone-"))
    find(contains="tmux  "); shot("started")


@step("a beginner's key waits over a restart, opens the server, and a look changes nothing")
def _():
    def key():
        find(tag="guide-ready")
        return next(n.attrib["text"] for n in nodes() if n.attrib.get("text", "").startswith("ssh-ed25519 "))
    for _ in range(3):
        if there(desc="Add server"): break
        shell("input keyevent 4"); time.sleep(0.8)
    tap(desc="Add server"); tap(tag="guide"); tap(tag="guide-rent")
    find(contains="ssh-ed25519 "); line = key(); shot("guide-key")
    shell(f"am force-stop {PKG}"); launch()
    for _ in range(3):
        if there(desc="Add server"): break
        shell("input keyevent 4"); time.sleep(0.8)
    tap(desc="Add server"); tap(tag="guide"); find(text="Your key is waiting"); tap(tag="guide-rent")
    find(contains="ssh-ed25519 "); assert key() == line, "another key after the restart"
    tap(tag="guide-ready")
    tap(tag="guide-address"); type_text(f"{getpass.getuser()}@10.0.2.2:{PORT}"); shell("input keyevent 4"); time.sleep(0.6)
    tap(tag="guide-connect"); tap(text="This is my server")
    # The server does not know the key yet, and this one takes no passwords.
    find(text="The server does not know your key"); shot("guide-key-unknown")
    with open(f"{LAB}/authorized", "a") as f: f.write(line + "\n")
    before = sorted(os.listdir(f"{LAB}/home"))
    shell("input keyevent 4"); time.sleep(0.6); tap(tag="guide-ready"); tap(tag="guide-connect")
    find(60, tag="found-terminal"); shot("guide-found")
    assert sorted(os.listdir(f"{LAB}/home")) == before, "looking changed something"
    tap(tag="found-terminal"); find(tag="terminal")


@step("an update to the private signing key keeps the data and shuts out the public key")
def _():
    adb("install", "-r", ROTATED, check=True)
    launch()
    # It opens where the person was last, and that is another server by now.
    if not there(text="Studio box"): shell("input keyevent 4"); time.sleep(1)
    find(text="Studio box")
    refused = adb("install", "-r", NEW)
    assert "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in refused or "signatures do not match" in refused, refused


log = adb("logcat", "-d")
crash = [l for l in log.splitlines() if "FATAL EXCEPTION" in l or ("AndroidRuntime" in l and PKG in l)]
# Fingerprints only: neither key material nor what was typed may be in the log.
leaks = [l[:80] for l in log.splitlines() if "PRIVATE KEY" in l or "before-drop" in l]
results.append(("ok" if not crash else "FAIL", "no crash", "\n".join(crash[:5])))
results.append(("ok" if not leaks else "FAIL", "nothing secret in the log", "\n".join(leaks[:5])))
with open(f"{OUT}/result.txt", "w") as f:
    for r in results: f.write(" | ".join(x.replace("\n", "\n      ") for x in r) + "\n")
    if crash:
        i = log.index("FATAL EXCEPTION"); f.write(log[i:i + 4000])
print(open(f"{OUT}/result.txt").read())
sys.exit(any(r[0] == "FAIL" for r in results))
