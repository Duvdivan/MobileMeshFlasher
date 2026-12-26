"""What can be seen on a board, read from the two projects' firmware source: its screen, radio chip and GPS.

Used by make_catalog.py. Nothing here comes from memory of what a board looks like. Each fact is what the
firmware for that board is built to drive:

  Meshtastic   variants/**/variant.h and the board's build flags. The header is read the way the compiler
               would read it for that board (#ifdef and #include are followed), because several boards
               share one header and differ by a flag.
  MeshCore     the build flags of every firmware a board is offered: DISPLAY_CLASS, RADIO_CLASS, GPS pins.

What the source can and cannot say:

  screen   Stated well. A screen kind is one of none / mono / colour / epaper. Meshtastic firmware that
           names no screen looks for a small black-and-white one at start-up, so such a board is recorded
           as "mono or none".
  radio    Stated well, but firmware for some boards tries several chips, so a board can list several.
  gps      Stated loosely. Firmware names GPS pins for boards with a GPS socket as well as for boards with
           a GPS built in, so True means "the firmware expects a GPS could be there", and only False
           ("the firmware has no GPS for this board") can rule a board out.
"""
import os, re

MONO, COLOUR, EPAPER, NONE = "MONO", "COLOUR", "EPAPER", "NONE"


def parse_inis(paths):
    """PlatformIO sections by name, each a dict of its settings; continuation lines are joined with newlines."""
    sections = {}
    for ini in paths:
        cur = key = None
        for line in open(ini, encoding="utf-8", errors="replace"):
            stripped = line.strip()
            m = re.match(r"\[([^\]]+)\]", stripped)
            if m:
                cur = m.group(1); sections[cur] = {"_dir": os.path.dirname(ini)}; key = None; continue
            if cur is None or not stripped or stripped[0] in ";#": continue
            m = re.match(r"([\w.]+)\s*=\s*(.*)", line)
            if m and not line[0].isspace():
                key = m.group(1); sections[cur][key] = m.group(2).strip()
            elif key and line[0].isspace():
                sections[cur][key] += "\n" + stripped
    return sections


def build_flags(sections, name, depth=0):
    """A section's build flags with every ${other.build_flags} reference and inherited section followed."""
    s = sections.get(name)
    if s is None or depth > 10: return "", []
    text, dirs = s.get("build_flags", ""), [s["_dir"]]
    for ref in re.findall(r"\$\{([^}]+)\.build_flags\}", text):
        t, d = build_flags(sections, ref, depth + 1); text += "\n" + t; dirs += d
    for parent in (s.get("extends") or "").split(","):
        parent = parent.strip()
        if parent and "build_flags" not in s:
            t, d = build_flags(sections, parent, depth + 1); text += "\n" + t; dirs += d
        elif parent:
            dirs += build_flags(sections, parent, depth + 1)[1]
    return text, dirs


def flag_defines(text):
    """-D NAME and -D NAME=value in a build flags string, as a dict."""
    return {n: (v or "") for n, v in re.findall(r"-D\s*([A-Za-z_]\w*)(?:=(\S+))?", text)}


# ---- a small C preprocessor: enough to read a variant.h the way one board's build would ------------
def _condition(expr, defined):
    """True / False for an #if made of defined(X), names set to a whole number, !, &&, ||; None for anything else."""
    expr = re.sub(r"//.*", "", expr).strip()
    expr = re.sub(r"defined\s*\(\s*(\w+)\s*\)|defined\s+(\w+)", lambda m: " 1 " if (m.group(1) or m.group(2)) in defined else " 0 ", expr)
    def value(m):
        # as in C, a name that is not defined counts as 0; one defined as something other than a number is left alone
        v = defined.get(m.group(0), "0").strip("() ")
        return (" 1 " if int(v) else " 0 ") if re.fullmatch(r"\d+", v) else m.group(0)
    expr = re.sub(r"\b[A-Za-z_]\w*\b", value, expr)
    if not re.fullmatch(r"[\s01!&|()]+", expr): return None
    try:
        return bool(eval(expr.replace("&&", " and ").replace("||", " or ").replace("!", " not ")))
    except SyntaxError:
        return None


def read_header(path, defined, include_dirs, sure=None, maybe=None, depth=0):
    """Collects the #defines a header makes, given the names already [defined] (a dict of name to value).

    Returns (sure, maybe): those made unconditionally or under a condition that holds, and those under a
    condition this reader cannot decide. A name not in [defined] is taken as not defined.
    """
    sure = {} if sure is None else sure
    maybe = {} if maybe is None else maybe
    if depth > 6 or not os.path.exists(path): return sure, maybe
    text = re.sub(r"/\*.*?\*/", "", open(path, encoding="utf-8", errors="replace").read(), flags=re.S).replace("\\\n", " ")
    stack = []                                   # each: [state of this branch, whether any branch so far held]
    def active():
        if any(s[0] is False for s in stack): return False
        return None if any(s[0] is None for s in stack) else True
    for line in text.splitlines():
        m = re.match(r"\s*#\s*(\w+)\s*(.*)", line)
        if not m: continue
        word, rest = m.group(1), m.group(2).strip()
        if word in ("ifdef", "ifndef", "if"):
            name = rest.split()[0] if rest.split() else ""
            state = (name in defined) if word == "ifdef" else (name not in defined) if word == "ifndef" else _condition(rest, defined)
            stack.append([state, state])
        elif word in ("elif", "else") and stack:
            taken = stack[-1][1]
            now = True if word == "else" else _condition(rest, defined)
            if taken is True: state = False
            elif taken is None: state = None if now is not False else False
            else: state = now
            stack[-1] = [state, True if True in (taken, state) else None if None in (taken, state) else False]
        elif word == "endif" and stack:
            stack.pop()
        elif word == "define" and active() is not False:
            d = re.match(r"(\w+)(?:\s+(.*?))?\s*(?://.*)?$", rest)
            if not d or "(" in d.group(1): continue
            if active():
                sure[d.group(1)] = defined[d.group(1)] = (d.group(2) or "").strip()
            else:
                maybe[d.group(1)] = (d.group(2) or "").strip()
        elif word == "undef" and active():
            sure.pop(rest.split()[0], None); defined.pop(rest.split()[0], None)
        elif word == "include" and active() is not False:
            inc = re.match(r'"([^"]+)"', rest)
            if not inc: continue
            for base in [os.path.dirname(path)] + include_dirs:
                target = os.path.join(base, inc.group(1))
                if os.path.exists(target):
                    read_header(target, defined, include_dirs, sure if active() else maybe, maybe, depth + 1); break
    return sure, maybe


# ---- Meshtastic -----------------------------------------------------------------------------------
MT_RADIOS = {"USE_SX1262": "SX1262", "USE_SX1268": "SX1268", "USE_RF95": "SX1276", "USE_SX1280": "SX1280",
             "USE_LR1110": "LR1110", "USE_LR1120": "LR1120", "USE_LR1121": "LR1121", "USE_LR2021": "LR2021", "USE_LLCC68": "LLCC68"}
MT_MONO = {"USE_SSD1306", "USE_SH1106", "USE_SH1107", "USE_SH1107_128_64", "USE_ST7567", "USE_SSD1306_72_40"}
MT_COLOUR = re.compile(r"^(HAS_SPI_TFT|USE_TFTDISPLAY|HAS_TFT|USE_ST77\w+|ILI\d+_DRIVER|(ST77\w+|ILI\w+|HX8357|GC9A01|ST7701|TFT)_CS)$")
MT_GPS_PIN = re.compile(r"^(GPS_RX_PIN|GPS_TX_PIN|PIN_GPS_RX|PIN_GPS_TX)$")


def _on(defs, name):
    """Whether a define is set to something other than 0."""
    return name in defs and defs[name].strip("() ") not in ("0", "false")


def meshtastic_features(sections, firmware_root, target):
    """(screens, radios, gps) for one Meshtastic firmware target, or None if its source could not be found."""
    text, dirs = build_flags(sections, "env:" + target)
    if not text and not dirs: return None
    flags = flag_defines(text)
    include_dirs = [os.path.join(firmware_root, p) for p in re.findall(r"-I\s*(\S+)", text)]
    header = next((os.path.join(d, "variant.h") for d in include_dirs + dirs if os.path.exists(os.path.join(d, "variant.h"))), None)
    if header is None: return None
    sure, maybe = read_header(header, dict(flags), include_dirs)
    defs = {**maybe, **sure, **flags}

    screens = []
    if _on(defs, "USE_EINK"): screens.append(EPAPER)
    if any(MT_COLOUR.match(k) and _on(defs, k) for k in defs): screens.append(COLOUR)
    if any(k in defs for k in MT_MONO): screens.append(MONO)
    if not screens:
        off = ("HAS_SCREEN" in defs and not _on(defs, "HAS_SCREEN")) or _on(defs, "MESHTASTIC_EXCLUDE_SCREEN")
        # No screen named. Where the source says outright there is one, its kind is simply not stated here;
        # otherwise the firmware looks for a small black-and-white one at start-up, which may not be fitted.
        screens = [NONE] if off else [] if _on(defs, "HAS_SCREEN") else [MONO, NONE]
    radios = [name for key, name in MT_RADIOS.items() if key in defs]
    no_gps = ("HAS_GPS" in defs and not _on(defs, "HAS_GPS")) or _on(defs, "NO_GPS") or _on(defs, "MESHTASTIC_EXCLUDE_GPS")
    pins = [k for k in defs if MT_GPS_PIN.match(k) and "NOT_A_PIN" not in defs[k] and defs[k].strip("() ") != "-1"]
    return screens, radios, bool(pins) and not no_gps


# ---- MeshCore -------------------------------------------------------------------------------------
MC_DISPLAYS = {"SSD1306Display": MONO, "SH1106Display": MONO, "SH1107Display": MONO, "U8g2Display": MONO, "AutoDetectDisplay": MONO,
               "ST7735Display": COLOUR, "ST7789Display": COLOUR, "ST7789LCDDisplay": COLOUR, "NV3001BDisplay": COLOUR, "SCIndicatorDisplay": COLOUR,
               "GxEPDDisplay": EPAPER, "E213Display": EPAPER, "E290Display": EPAPER, "NullDisplayDriver": NONE}
MC_RADIOS = {"CustomSX1262": "SX1262", "CustomSX1268": "SX1268", "CustomSX1276": "SX1276", "CustomLR1110": "LR1110",
             "CustomLR1121": "LR1121", "CustomLR2021": "LR2021", "CustomSTM32WLx": "STM32WL"}
MC_GPS_PIN = re.compile(r"^(PIN_GPS_RX|PIN_GPS_TX|GPS_RX|GPS_TX)$")


def meshcore_features(sections, env_names):
    """(screens, radios, gps) over every firmware a MeshCore board is offered. gps is True or None, never False:
    MeshCore's source names GPS pins where there are some and says nothing where there are none."""
    screens, radios, gps, unknown = [], [], None, []
    for env in env_names:
        defs = flag_defines(build_flags(sections, env)[0])
        shown = defs.get("DISPLAY_CLASS")
        if shown:
            kind = MC_DISPLAYS.get(shown)
            if kind is None: unknown.append(shown)
            elif kind not in screens: screens.append(kind)
        radio = MC_RADIOS.get(defs.get("RADIO_CLASS", ""))
        if radio and radio not in radios: radios.append(radio)
        if any(MC_GPS_PIN.match(k) for k in defs): gps = True
    # a board whose firmware drives a screen in some builds and none in others (a repeater build) has a screen
    if len(screens) > 1 and NONE in screens: screens.remove(NONE)
    # builds were found and not one of them drives a screen: MeshCore's firmware for this board has none
    if env_names and not screens and not unknown: screens = [NONE]
    return screens, radios, gps, unknown


def merge(a, b):
    """Two sources' features for what is one board: every screen and radio either names; GPS if either expects one."""
    screens = a[0] + [s for s in b[0] if s not in a[0]]
    radios = a[1] + [r for r in b[1] if r not in a[1]]
    gps = True if True in (a[2], b[2]) else False if False in (a[2], b[2]) else None
    return screens, radios, gps
