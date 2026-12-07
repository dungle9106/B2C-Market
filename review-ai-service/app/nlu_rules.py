"""The backend's hand-written rules, in Python, so the trained models are compared with exactly what runs today.

  query_rules(norm)          ChatbotService.parsePrice + SpecQuery.parse (price range, spec filters, preferences)
  spec_rules(name, desc)     the numeric part of SpecExtractor.extract (RAM, storage, battery, screen, camera, power, volume)

Same patterns, same order, same units as the Java code (backend/src/main/java/.../service/spec/). Benchmark only:
the backend keeps running its own Java rules; when a model is switched on it fills what the rules missed.
"""
import re

from .lexicon import normalize

# ==================== price (ChatbotService.parsePrice) ====================

AMOUNT = r"(\d{1,3}(?:[.,]\d{3})+|\d+(?:[.,]\d+)?)\s*(trieu|nghin|ngan|tr|cu|k)?\b"
P_BETWEEN = re.compile(r"(?:tu|khoang)\s*" + AMOUNT + r"\s*(?:den|toi|-)\s*" + AMOUNT)
P_MAX = re.compile(r"(?:duoi|nho hon|it hon|khong qua|toi da|re hon|<)\s*" + AMOUNT)
P_MIN = re.compile(r"(?:tren|lon hon|nhieu hon|it nhat|toi thieu|>)\s*" + AMOUNT)
P_AROUND = re.compile(r"(?:tam|khoang|gia)\s*" + AMOUNT)


def amount(number, unit):
    # "2.000.000" is grouped even with a unit after it ("duoi 2.000.000 k": the Java code threw here, now fixed too)
    grouped = re.fullmatch(r"\d{1,3}([.,]\d{3}){2,}", number) or (unit is None and re.fullmatch(r"\d{1,3}([.,]\d{3})+", number))
    n = float(re.sub(r"[.,]", "", number) if grouped else number.replace(",", "."))
    if unit is None or grouped:
        return n * 1000 if n < 1000 else n
    return n * 1_000_000 if unit in ("tr", "trieu", "cu") else n * 1000


def parse_price(norm):
    """(min, max) in VND or None."""
    m = P_BETWEEN.search(norm)
    if m:
        unit = m.group(4) or m.group(2)
        return amount(m.group(1), m.group(2) or unit), amount(m.group(3), unit)
    lo = hi = None
    m = P_MAX.search(norm)
    if m:
        hi = amount(m.group(1), m.group(2))
    m = P_MIN.search(norm)
    if m:
        lo = amount(m.group(1), m.group(2))
    if lo is not None or hi is not None:
        return lo, hi
    m = P_AROUND.search(norm)
    if m and m.group(2):
        mid = amount(m.group(1), m.group(2))
        return mid * 0.7, mid * 1.3
    return None


# ==================== specs asked for (SpecQuery.parse) ====================

MIN_WORDS = r"(?:tu|tren|it nhat|toi thieu|>=?)?\s*"
Q_RAM = re.compile(r"\bram\s*" + MIN_WORDS + r"(\d{1,3})\s*(?:gb|g)?\b|\b(\d{1,3})\s*(?:gb|g)\s*ram\b")
Q_STORAGE = re.compile(r"\b(?:ssd|rom|bo nho(?: trong)?|o cung|dung luong)\s*" + MIN_WORDS
                       + r"(\d{1,4})\s*(gb|tb|g|t)\b|\b(\d{1,4})\s*(gb|tb)\s*(?:ssd|rom|bo nho)\b")
Q_BARE_GB = re.compile(r"\b(32|64|128|256|512|1024|1|2)\s*(gb|tb)\b")
Q_BATTERY = re.compile(r"\b(?:pin\s*)?" + MIN_WORDS + r"(\d{4,5})\s*mah\b")
Q_CAMERA = re.compile(r"\b(?:camera\s*)?" + MIN_WORDS + r"(\d{1,3})\s*mp\b")
Q_SCREEN = re.compile(r"\b(?:man hinh\s*)?(tu|tren|duoi)?\s*(\d{1,2}(?:[.,]\d)?)\s*inch\b")
Q_PREFS = {
    "battery": re.compile(r"\bpin (trau|tot|khoe|lau|ben|dung lau|cao|manh|xin|ngon)\b"),
    "camera_mp": re.compile(r"\b(camera|chup anh|chup hinh|chup) (dep|tot|xin|net|ngon|chat)\b"),
    "screen_inch": re.compile(r"\bman hinh (lon|to|rong)\b"),
    "ram_gb": re.compile(r"\b(?:de |cho |phuc vu |chuyen )?(?:hoc |lam |viec )?(lap trinh|code|coding|do hoa|thiet ke|dung phim|edit video|choi game|gaming|chien game)\b"),
}


def _gb(n, unit):
    v = float(n)
    return v * 1024 if unit.startswith("t") else v


def _cut(s, m):
    return s[:m.start()] + " " + s[m.end():]


def parse_specs(norm):
    """{key: min value} (screen: the size asked) and the preferences, as SpecQuery.parse."""
    s = " " + re.sub(r"\s+", " ", (norm or "").replace(",", " ")) + " "
    req, pref = {}, []
    m = Q_RAM.search(s)
    if m:
        req["ram_gb"] = float(m.group(1) or m.group(2))
        s = _cut(s, m)
    m = Q_STORAGE.search(s)
    if m:
        n, unit = (m.group(1), m.group(2)) if m.group(1) else (m.group(3), m.group(4))
        req["storage_gb"] = _gb(n, unit)
        s = _cut(s, m)
    else:
        m = Q_BARE_GB.search(s)
        if m and _gb(m.group(1), m.group(2)) >= 32:
            req["storage_gb"] = _gb(m.group(1), m.group(2))
            s = _cut(s, m)
    m = Q_BATTERY.search(s)
    if m:
        req["battery_mah"] = float(m.group(1))
        s = _cut(s, m)
    m = Q_CAMERA.search(s)
    if m:
        req["camera_mp"] = float(m.group(1))
        s = _cut(s, m)
    m = Q_SCREEN.search(s)
    if m:
        req["screen_inch"] = float(m.group(2).replace(",", "."))
        s = _cut(s, m)
    for key, p in Q_PREFS.items():
        m = p.search(s)
        if m:
            pref.append(key)
            s = _cut(s, m)
    return req, pref


def query_rules(text):
    """What the chatbot reads from a question today: {slots: {key: value}, prefs: [...]}."""
    norm = normalize(text)
    slots, prefs = parse_specs(norm)
    price = parse_price(norm)
    if price:
        if price[0] is not None:
            slots["price_min"] = price[0]
        if price[1] is not None:
            slots["price_max"] = price[1]
    return {"slots": slots, "prefs": prefs}


# ==================== specs in a description (SpecExtractor.extract, numbers) ====================

E_RAM_STORAGE = re.compile(r"\b(\d{1,2})\s*GB\s*/\s*(\d{2,4})\s*(GB|TB)\b|\b(\d{1,2})\s*GB\s*/\s*(\d)\s*(TB)\b", re.I)
E_RAM = re.compile(r"\bRAM\s*:?\s*(\d{1,3})\s*GB\b|\b(\d{1,3})\s*GB\s*RAM\b", re.I)
E_STORAGE = re.compile(r"\b(?:SSD|ROM|bộ nhớ(?: trong)?|ổ cứng|dung lượng)\s*:?\s*(\d{1,4})\s*(GB|TB)\b|\b(\d{1,4})\s*(GB|TB)\s*(?:SSD|ROM)\b", re.I)
E_BARE = re.compile(r"\b(32|64|128|256|512|1024|1|2)\s*(GB|TB)\b", re.I)
E_BATTERY = re.compile(r"\b(\d{3,5})\s*mAh\b", re.I)
E_SCREEN = re.compile(r"\b(\d{1,2}(?:[.,]\d{1,2})?)\s*(?:inch|\"|”|'')(?![a-z])", re.I)
E_CAMERA = re.compile(r"\b(\d{1,3})\s*MP\b", re.I)
E_VOLUME = re.compile(r"\b(\d{1,4}(?:[.,]\d)?)\s*(ml|l|lít)\b", re.I)
E_POWER = re.compile(r"\b(\d{1,4})\s*W\b", re.I)


def _num(v):
    v = float(v)
    return int(v) if v == int(v) else v


def spec_rules(name, description):
    """{key: number} as SpecExtractor.extract reads them (the numeric fields only)."""
    text = (name or "") + "\n" + (description or "")
    out = {}
    m = E_RAM_STORAGE.search(text)
    if m:
        first = m.group(1) is not None
        out["ram_gb"] = _num(m.group(1) if first else m.group(4))
        size, unit = (m.group(2), m.group(3)) if first else (m.group(5), m.group(6))
        out["storage_gb"] = _num(int(size) * 1024 if unit.upper() == "TB" else size)
    m = E_RAM.search(text)
    if "ram_gb" not in out and m:
        out["ram_gb"] = _num(m.group(1) or m.group(2))
    m = E_STORAGE.search(text)
    if "storage_gb" not in out and m:
        size, unit = (m.group(1), m.group(2)) if m.group(1) else (m.group(3), m.group(4))
        out["storage_gb"] = _num(int(size) * 1024 if unit.upper() == "TB" else size)
    m = E_BARE.search(name or "")
    if "storage_gb" not in out and m and str(_num(m.group(1))) != str(out.get("ram_gb")):
        out["storage_gb"] = _num(int(m.group(1)) * (1024 if m.group(2).upper() == "TB" else 1))
    m = E_BATTERY.search(text)
    if m:
        out["battery_mah"] = _num(m.group(1))
    m = E_SCREEN.search(text)
    if m:
        d = float(m.group(1).replace(",", "."))
        if 1 <= d <= 100:
            out["screen_inch"] = _num(d)
    m = E_CAMERA.search(text)
    if m:
        out["camera_mp"] = _num(m.group(1))
    m = E_VOLUME.search(text)
    if m:
        v = float(m.group(1).replace(",", "."))
        if m.group(2).lower() != "ml":
            v *= 1000
        if 0 < v <= 50_000:
            out["volume_ml"] = _num(v)
    m = E_POWER.search(text)
    if m:
        out["power_w"] = _num(m.group(1))
    # SpecCatalog.clean keeps any number, even a wrong "0" read from "5.000 mAh"
    return out
