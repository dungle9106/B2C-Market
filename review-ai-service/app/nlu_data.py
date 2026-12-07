"""Training data for the two language models, generated from the catalogue in the database.

  queries(products)        buyers' questions: "mk can dt ram 8g duoi 5tr pin trau" with their labels
                           (category, slots: ram_gb / storage_gb / battery_mah / camera_mp / screen_inch / price_min /
                           price_max, preferences) — built from every product's name, brand and category
  descriptions(products)   sellers' descriptions written in many styles ("8GB/256GB", "Dung lượng pin: 5.000 mAh",
                           "Camera trước 12MP, camera sau 48MP", "Sạc nhanh 33W"...) with the specs they state

Every phrasing exists in two sets: most are used for training, some only for testing ("unseen phrasings"), so the
test says whether a model understands a way of writing it was never shown, not only new products.
Split by product too: a product's questions/descriptions are all on one side.
The chatbot test conversations (scripts/demo-data/chatbot-cases.mjs) are never generated: they stay a held-out test.
"""
import math
import os
import random
import re

from .lexicon import normalize

# ==================== text -> tokens (shared by the generator and the models) ====================

TOKEN = re.compile(r"\d+(?:[.,]\d+)*|[a-z]+|[\"/+]")


def tokens(text):
    """Accent-free tokens, digits apart from letters ("ram8g" -> ram 8 g), one list per line."""
    out = []
    for line in (text or "").split("\n"):
        t = normalize(line.replace("”", '"').replace("''", '"').replace('"', " qinch ").replace("/", " qslash ").replace("+", " qplus "))
        toks = TOKEN.findall(t)
        out.append(['"' if w == "qinch" else "/" if w == "qslash" else "+" if w == "qplus" else w.rstrip(".,") for w in toks])
    return out


# ==================== what kind of product it is ====================

def kind_of(category, parent, name):
    c, p, n = normalize(category), normalize(parent or ""), normalize(name)
    if "sac du phong" in n or "pin du phong" in n:
        return "powerbank"
    if c == "dien thoai":
        return "phone"
    if c.startswith("may tinh"):
        return "laptop"
    if c in ("may anh", "camera hanh trinh action cam"):
        return "camera"
    if c == "dong ho thong minh":
        return "watch"
    if c == "may choi game" or "o cung" in n or n.startswith("usb"):
        return "storage"
    if c in ("do dien nha bep",) or (c == "nha bep" and any(w in n for w in ("noi", "am ", "binh"))):
        return "kitchen"
    if c in ("may loc khong khi quat", "may hut bui", "ban ui may may", "dung cu dien", "thiet bi chieu sang"):
        return "appliance"
    if c in ("do uong", "cham soc da", "cham soc toc", "nuoc hoa", "nuoc giat nuoc xa", "nuoc rua chen", "chat tay rua",
             "cham soc ca nhan", "dau nhot cham soc xe"):
        return "liquid"
    return "other"


UNIT_NUMBER = re.compile(r"\b\d+(?:[.,]\d+)?\s*(?:gb|tb|mah|mp|inch|w|ml|l|lit|kg|g|cm|mm|v)\b(?:\s*/\s*\d+\s*(?:gb|tb))?")


def subjects(name, category, brand):
    """Ways a buyer names the product: "dien thoai", "dien thoai iphone", "iphone 13 pro"... (no spec numbers)."""
    words = name.replace("(", " ").replace(")", " ").split()
    kind = []
    for k, w in enumerate(words):
        if k and (any(ch.isupper() for ch in w) or any(ch.isdigit() for ch in w)):
            break
        kind.append(w)
    kind = normalize(" ".join(kind[:5]))
    clean = UNIT_NUMBER.sub(" ", normalize(name))
    clean = re.sub(r"\s+", " ", clean).strip()
    b = normalize(brand or "")
    # the full name too: its model numbers ("xoay 360 do", "54 thanh", "3x3") are no price and no spec
    out = {kind, " ".join(kind.split()[:2]), " ".join(clean.split()[:5]), " ".join(clean.split()[:8])}
    if b and b not in kind:
        out.add(f"{' '.join(kind.split()[:2])} {b}")
        rest = clean.split(b, 1)[1].split()[:2] if b in clean else []
        out.add(" ".join([b] + rest))
    cat = normalize(category).replace(" & ", " ")
    for part in re.split(r"\s{2,}| va ", cat):
        if len(part.split()) <= 3:
            out.add(part.strip())
    return [s for s in out if s and len(s) > 1 and not re.search(r"\d", s.split()[0])]


# ==================== question pieces: (template, held out?) ====================

RAM_FORMS = [("ram {n}gb", 0), ("ram {n} gb", 0), ("ram {n}g", 0), ("{n}gb ram", 0), ("{n}g ram", 0), ("ram tu {n}gb", 0),
             ("ram toi thieu {n}gb", 0), ("ram{n}g", 0), ("ram {n} giga", 0), ("{n} giga ram", 0),
             ("ram tren {n} gb", 1), ("{n} gb ram tro len", 1), ("ram it nhat {n}g", 1), ("dung luong ram {n}gb", 1), ("ram toi thieu la {n}gb", 2), ("can ram {n}g", 2)]
STO_FORMS = [("bo nho {s}", 0), ("rom {s}", 0), ("ssd {s}", 0), ("{s} ssd", 0), ("o cung {s}", 0), ("dung luong {s}", 0),
             ("bo nho trong {s}", 0), ("{s}", 0), ("{s} rom", 0), ("bo nho tren {s}", 0),
             ("luu tru {s}", 1), ("ssd tu {s}", 1), ("bo nho toi thieu {s}", 1), ("{s} bo nho", 1), ("bo nho luu tru {s}", 2), ("rom toi thieu {s}", 2)]
BAT_FORMS = [("pin {n}mah", 0), ("pin {n} mah", 0), ("{n}mah", 0), ("pin tren {n}mah", 0), ("pin tu {n} mah", 0),
             ("dung luong pin {n}mah", 0), ("pin {k}k mah", 0), ("pin {dot} mah", 0),
             ("pin it nhat {n} mah", 1), ("pin {k} nghin mah", 1), ("{n} mah tro len", 1), ("vien pin {n}mah", 1), ("pin dung luong {n} mah", 2), ("pin tren {k}k mah", 2)]
CAM_FORMS = [("camera {n}mp", 0), ("camera {n} mp", 0), ("cam {n}mp", 0), ("{n}mp", 0), ("camera tren {n}mp", 0),
             ("camera {n} megapixel", 0), ("cam {n} cham", 0),
             ("camera chinh {n}mp", 1), ("chup {n}mp", 1), ("camera sau {n} mp", 1), ("camera do phan giai {n}mp", 2), ("cam sau {n}mp", 2)]
SCR_FORMS = [("man hinh {x} inch", 0), ("{x} inch", 0), ("man {x} inch", 0), ("man hinh {x} inches", 0),
             ("man hinh tu {x} inch", 0), ("{x} in", 0), ("man hinh {xc} inch", 0),
             ("man {x} inches", 1), ("kich thuoc man hinh {x} inch", 1), ("man hinh rong {x} inch", 1), ("man hinh co {x} inch", 2), ("{x} inch tro len", 2)]
PMAX_FORMS = [("duoi {p}", 0), ("khong qua {p}", 0), ("toi da {p}", 0), ("re hon {p}", 0), ("{p} do lai", 0),
              ("{p} tro xuong", 0), ("ngan sach {p}", 0), ("duoi {p} thoi", 0),
              ("chi co {p} thoi", 1), ("khong muon qua {p}", 1), ("it hon {p}", 1), ("khong vuot qua {p}", 2), ("duoi muc {p}", 2), ("{p} la toi da", 2)]
PMIN_FORMS = [("tren {p}", 0), ("it nhat {p}", 0), ("toi thieu {p}", 0), ("{p} tro len", 0), ("lon hon {p}", 0),
              ("tu {p} tro len", 1), ("hon {p}", 1), ("tu {p} tro di", 2), ("{p} tro di", 2)]
PAROUND_FORMS = [("tam {p}", 0), ("khoang {p}", 0), ("gia {p}", 0), ("tam gia {p}", 0), ("trong tam {p}", 0),
                 ("loanh quanh {p}", 1), ("{p} gi do", 1), ("co {p}", 1), ("chung {p}", 2), ("tam chung {p}", 2), ("{p} do", 2)]
RANGE_FORMS = [("tu {p1} den {p2}", 0), ("khoang {p1} den {p2}", 0), ("tu {p1} toi {p2}", 0), ("{p1} - {p2}", 0),
               ("tam {p1} den {p2}", 0), ("{p1} den {p2}", 1), ("trong khoang {p1} toi {p2}", 1), ("{p1} toi {p2}", 2), ("khoang tu {p1} den {p2}", 2)]
PREF_FORMS = {
    "battery": [("pin trau", 0), ("pin khoe", 0), ("pin dung lau", 0), ("pin ben", 0), ("pin tot", 0), ("pin lau", 0), ("pin ngon", 0),
                ("pin xai ca ngay", 1), ("pin cuc trau", 1), ("dung pin lau", 1), ("pin xai lau", 2), ("pin rat trau", 2)],
    "camera_mp": [("chup anh dep", 0), ("camera dep", 0), ("camera tot", 0), ("chup hinh dep", 0), ("camera xin", 0), ("chup anh net", 0),
                  ("selfie dep", 1), ("camera chat luong", 1), ("chup hinh net", 2), ("camera rat dep", 2)],
    "screen_inch": [("man hinh lon", 0), ("man hinh to", 0), ("man hinh rong", 0), ("man to", 1), ("man hinh bu", 1), ("man hinh rong rai", 2)],
    "ram_gb": [("hoc lap trinh", 0), ("choi game", 0), ("lam do hoa", 0), ("dung phim", 0), ("gaming", 0), ("code", 0),
               ("edit video", 0), ("chien game", 0), ("choi lien quan", 1), ("lap trinh java", 1), ("thiet ke 3d", 1), ("lam lap trinh", 2), ("choi game nang", 2)],
}
SLOTS_BY_KIND = {"phone": ["ram", "sto", "bat", "cam", "scr"], "laptop": ["ram", "sto", "scr"], "powerbank": ["bat"],
                 "camera": ["cam"], "storage": ["sto"]}
PREFS_BY_KIND = {"phone": ["battery", "camera_mp", "screen_inch"], "laptop": ["ram_gb", "screen_inch"], "powerbank": ["battery"]}

FRAMES = [("", ""), ("tim ", ""), ("mua ", ""), ("shop co ", " khong"), ("co ", " ko"), ("cho minh xem ", ""), ("can mua ", ""),
          ("goi y ", " voi"), ("minh can ", ""), ("ban co ", " k"), ("tu van ", " giup minh"), ("", " con hang khong"),
          ("muon mua ", ""), ("", " gia bao nhieu"), ("co ban ", " khong shop"), ("kiem ", ""), ("", " nao tot"),
          ("shop oi co ", " khong a"), ("dang tim ", ""), ("", " loai nao ngon")]
ABBREV = [("khong", "ko"), ("khong", "k"), ("duoc", "dc"), ("minh", "mk"), ("bao nhieu", "bn"), ("dien thoai", "dt"), ("tai nghe", "tn"),
          ("voi", "vs"), ("gi", "j"), ("roi", "r"), ("the nao", "ntn")]

# questions that are not about a product (no category): order, policy, small talk; a few carry a price
NONE_QUESTIONS = [
    "don hang cua minh dang o dau", "kiem tra don giup minh", "bao gio minh nhan duoc hang", "don minh giao chua",
    "phi ship bao nhieu", "co freeship khong", "giao hang mat bao lau", "co giao hoa toc khong", "thanh toan bang the duoc khong",
    "co tra gop khong", "co nhan cod khong", "chuyen khoan duoc khong", "minh muon huy don", "lam sao de tra hang",
    "hang loi thi doi the nao", "hoan tien mat bao lau", "chinh sach doi tra ra sao", "xin chao", "chao shop", "hello",
    "cam on nhe", "ok cam on", "shop oi", "alo", "co ai khong", "toi muon gap nhan vien", "cho gap nguoi that",
    "minh muon khieu nai", "tu van giup minh voi", "ban la ai", "hom nay thoi tiet the nao", "ke chuyen cuoi di",
    "1 cong 1 bang may", "ban ten gi", "doi mat khau the nao", "quen mat khau", "dang ky ban hang the nao",
    "lam sao de mo shop", "ma giam gia o dau", "voucher dung the nao", "xu dung de lam gi", "vong quay may man o dau",
    "tich diem the nao", "dia chi shop o dau", "gio lam viec cua shop", "ship ve ha noi bao lau", "co ship ra dao khong",
    "don duoc dong goi chua", "sao don bi huy", "toi bi tru tien 2 lan", "app bi loi", "khong dang nhap duoc",
    "lam sao doi dia chi giao hang", "ship cod co mat phi khong", "san pham ban chay nhat", "co gi hot khong",
    "goi y vai mon di", "co khuyen mai gi khong", "flash sale luc may gio", "mua nhieu co giam khong",
]
NONE_PRICED = [("{p} thoi", "max"), ("duoi {p} thoi", "max"), ("co cai nao re hon {p} khong", "max"), ("tam {p}", "around"),
               ("tren {p} cung duoc", "min"), ("ngan sach {p}", "max")]


def held_out_cases():
    """The chatbot test conversations, never generated as training questions."""
    path = os.path.join(os.path.dirname(__file__), "..", "..", "scripts", "demo-data", "chatbot-cases.mjs")
    try:
        text = open(path, encoding="utf-8").read()
    except OSError:
        return set()
    said = re.findall(r"one\('\w+',\s*'([^']*)'", text) + re.findall(r"say:\s*'([^']*)'", text)
    return {normalize(s) for s in said}


def price_text(v, rnd):
    """A price as buyers write it, and its value: (text, value in VND)."""
    if v >= 1_000_000:
        m = round(v / 1_000_000 * 2) / 2
        if m >= 10:
            m = round(m)
        whole = m == int(m)
        forms = [f"{m:g}tr", f"{m:g} tr", f"{m:g} trieu", f"{m:g} cu"]
        forms = [f.replace(".", ",") if rnd.random() < 0.3 else f for f in forms]
        if not whole:
            forms.append(f"{int(m)}tr{int(round((m - int(m)) * 10))}")
        else:
            forms.append(f"{int(m * 1_000_000):,}".replace(",", "."))
        return rnd.choice(forms), m * 1_000_000
    k = max(10, int(round(v / 1000 / 10) * 10))
    forms = [f"{k}k", f"{k} k", f"{k} nghin", f"{k} ngan", f"{k}"]
    return rnd.choice(forms), k * 1000


def _form(forms, rnd, held):
    """held: 0 a training phrasing, 1 one kept for the test, 2 one kept for the validation (choosing how to join the rules)."""
    pool = [f for f, h in forms if h == held] or [f for f, h in forms if h == 0]
    return rnd.choice(pool)


def slot_piece(slot, rnd, held, kind):
    """(text, {key: value})."""
    if slot == "ram":
        n = rnd.choice([4, 6, 8, 12, 16] if kind == "phone" else [8, 16, 32])
        return _form(RAM_FORMS, rnd, held).format(n=n), {"ram_gb": float(n)}
    if slot == "sto":
        v = rnd.choice([64, 128, 256, 512] if kind == "phone" else [256, 512, 1024, 2048])
        if v >= 1024:
            s = rnd.choice([f"{v // 1024}tb", f"{v // 1024} tb"])
        else:
            s = rnd.choice([f"{v}gb", f"{v} gb", f"{v}g", f"{v} giga"])
        form = _form(STO_FORMS, rnd, held)
        if form == "{s}" and not re.search(r"gb|tb", s):
            s = f"{v}gb" if v < 1024 else f"{v // 1024}tb"
        return form.format(s=s), {"storage_gb": float(v)}
    if slot == "bat":
        n = rnd.choice([10000, 20000] if kind == "powerbank" else [4000, 4500, 5000, 6000])
        form = _form(BAT_FORMS, rnd, held)
        return form.format(n=n, k=n // 1000, dot=f"{n:,}".replace(",", ".")), {"battery_mah": float(n)}
    if slot == "cam":
        n = rnd.choice([12, 24, 48, 50, 64, 108] if kind == "phone" else [20, 24, 26, 45])
        return _form(CAM_FORMS, rnd, held).format(n=n), {"camera_mp": float(n)}
    if slot == "scr":
        x = rnd.choice([6.1, 6.5, 6.7, 6.8] if kind == "phone" else [13.3, 14.0, 15.6, 16.0])
        xs = f"{x:g}"
        return _form(SCR_FORMS, rnd, held).format(x=xs, xc=xs.replace(".", ",")), {"screen_inch": x}
    raise ValueError(slot)


def _unit_if_first(form, text):
    """A bare "360" is a price only after a price word ("duoi 360"): "cay lau nha 360" is a model number."""
    return text + "k" if form.startswith("{p}") and re.fullmatch(r"\d+", text) else text


def price_piece(price, rnd, held):
    kind = rnd.choices(["max", "min", "around", "range"], [5, 1.5, 3, 1.5])[0]
    if kind == "range":
        a, va = price_text(price * rnd.uniform(0.6, 0.85), rnd)
        b, vb = price_text(price * rnd.uniform(1.1, 1.5), rnd)
        if vb <= va:
            return price_piece(price, rnd, held)
        # "tu 1 den 2 trieu": the unit written once
        if rnd.random() < 0.3 and re.fullmatch(r"\d+(?:[.,]5)?\s?(tr|trieu)", a) and re.search(r"(tr|trieu)$", b):
            a = re.sub(r"\s?(tr|trieu)$", "", a)
        form = _form(RANGE_FORMS, rnd, held)
        return form.format(p1=a if not form.startswith("{p1}") else _unit_if_first("{p}", a), p2=b), {"price_min": va, "price_max": vb}
    text, v = price_text(price * rnd.uniform(0.9, 1.4), rnd)
    if kind == "max":
        form = _form(PMAX_FORMS, rnd, held)
        return form.format(p=_unit_if_first(form, text)), {"price_max": v}
    if kind == "min":
        text, v = price_text(price * rnd.uniform(0.5, 0.9), rnd)
        form = _form(PMIN_FORMS, rnd, held)
        return form.format(p=_unit_if_first(form, text)), {"price_min": v}
    if not re.search(r"[a-z]", text) and v < 1_000_000:
        text += "k"  # "tam 500" is not a price for the rules either: a unit is needed
        v = float(text[:-1]) * 1000
    return _form(PAROUND_FORMS, rnd, held).format(p=text), {"price_min": v * 0.7, "price_max": v * 1.3}


def noisy(text, rnd):
    for a, b in ABBREV:
        if f" {a} " in f" {text} " and rnd.random() < 0.3:
            text = f" {text} ".replace(f" {a} ", f" {b} ").strip()
    words = text.split()
    if rnd.random() < 0.15:
        k = rnd.randrange(len(words))
        w = words[k]
        if len(w) >= 4 and w.isalpha():
            i = rnd.randrange(1, len(w) - 1)
            words[k] = w[:i] + w[i + 1:] if rnd.random() < 0.5 else w[:i] + w[i] + w[i:]
    return " ".join(words)


def make_query(subject, kind, price, rnd, held):
    """One question about a product: (text, slots, prefs)."""
    pieces, slots, prefs = [], {}, []
    can = SLOTS_BY_KIND.get(kind, [])
    if can and rnd.random() < (0.75 if held else 0.55):
        for s in rnd.sample(can, k=min(len(can), rnd.choice([1, 1, 2]))):
            t, v = slot_piece(s, rnd, held, kind)
            pieces.append(t)
            slots.update(v)
    pk = PREFS_BY_KIND.get(kind, [])
    if pk and rnd.random() < 0.35:
        p = rnd.choice(pk)
        form = _form(PREF_FORMS[p], rnd, held)
        pieces.append(("de " if p == "ram_gb" and rnd.random() < 0.5 else "") + form)
        prefs.append(p)
    if rnd.random() < (0.55 if held else 0.4):
        t, v = price_piece(price, rnd, held)
        pieces.append(t)
        slots.update(v)
    rnd.shuffle(pieces)
    pre, post = rnd.choice(FRAMES)
    text = noisy(f"{pre}{subject}", rnd) + (" " + " ".join(pieces) if pieces else "") + post
    return re.sub(r"\s+", " ", text).strip(), slots, prefs


def queries(products, seed=7, per_product=8, test_share=0.2):
    """{train, val, test_seen, test_unseen}: [{text, category, slots, prefs, product}]."""
    rnd = random.Random(seed)
    skip = held_out_cases()
    ids = sorted({p["id"] for p in products})
    rnd.shuffle(ids)
    n_test = int(len(ids) * test_share)
    test_ids, val_ids = set(ids[:n_test]), set(ids[n_test:n_test + n_test // 2])
    out = {"train": [], "val": [], "test_seen": [], "test_unseen": []}
    for p in products:
        kind = kind_of(p["category"], p["parent"], p["name"])
        subs = subjects(p["name"], p["category"], p.get("brand"))
        split = "test" if p["id"] in test_ids else "val" if p["id"] in val_ids else "train"
        # electronics carry the specs and the preferences: more questions about them
        for k in range(per_product * (3 if kind in SLOTS_BY_KIND else 1)):
            held = (1 if split == "test" else 2 if split == "val" else 0) if k % 2 == 1 else 0
            text, slots, prefs = make_query(rnd.choice(subs), kind, float(p["price"]), rnd, held)
            if text in skip:
                continue
            row = {"text": text, "category": p["category"], "slots": slots, "prefs": prefs, "product": p["id"]}
            out["test_unseen" if held == 1 else "test_seen" if split == "test" else split].append(row)
    # questions with no product: the NONE class (a few with a price: "duoi 5 trieu thoi", a follow-up)
    none_rows = []
    for q in NONE_QUESTIONS:
        for _ in range(4):
            pre = rnd.choice(["", "", "cho minh hoi ", "shop oi ", "ad oi "])
            none_rows.append({"text": noisy(pre + q, rnd), "category": "NONE", "slots": {}, "prefs": []})
    for _ in range(60):
        form, kind = rnd.choice(NONE_PRICED)
        text, v = price_text(rnd.choice([200_000, 500_000, 2_000_000, 5_000_000, 10_000_000]), rnd)
        if kind == "around" and not re.search(r"[a-z]", text) and v < 1_000_000:
            text += "k"
            v = float(text[:-1]) * 1000
        slots = {"price_max": v} if kind == "max" else {"price_min": v} if kind == "min" else {"price_min": v * 0.7, "price_max": v * 1.3}
        none_rows.append({"text": form.format(p=text), "category": "NONE", "slots": slots, "prefs": []})
    rnd.shuffle(none_rows)
    cut = len(none_rows) // 5
    out["test_seen"] += none_rows[:cut]
    out["val"] += none_rows[cut:cut + cut // 2]
    out["train"] += none_rows[cut + cut // 2:]
    for rows in out.values():
        rnd.shuffle(rows)
    return out


# ==================== sellers' descriptions ====================

DESC_FORMS = {
    "ram": [("RAM: {n}GB", 0), ("Ram {n}GB", 0), ("Bộ nhớ RAM {n} GB", 0), ("{n}GB RAM", 0), ("RAM {n}G", 0), ("Ram {n} GB LPDDR5", 0),
            ("Dung lượng RAM: {n} GB", 1), ("RAM đa nhiệm {n}GB", 1), ("RAM {n}GB DDR5", 2)],
    "sto": [("Bộ nhớ trong: {s}", 0), ("ROM {s}", 0), ("SSD {s} NVMe", 0), ("Ổ cứng: {s} SSD", 0), ("Bộ nhớ {s}", 0), ("Dung lượng: {s}", 0),
            ("Dung lượng lưu trữ: {s}", 1), ("Lưu trữ {s}", 1), ("Bộ nhớ lưu trữ {s}", 2)],
    "ramsto": [("Phiên bản {r}GB/{s}", 0), ("Cấu hình {r}GB + {s}", 0), ("{r}/{s}", 0), ("RAM/ROM: {r}GB/{s}", 0),
               ("Bản {r}G-{s}", 1), ("{r}GB | {s}", 1), ("Version {r}GB {s}", 2)],
    "bat": [("Pin: {n} mAh", 0), ("Dung lượng pin {n}mAh", 0), ("Pin {dot} mAh", 0), ("Viên pin {n}mAh", 0), ("pin Li-Po {n} mAh", 0),
            ("Dung lượng pin: {dot}mAh", 1), ("Pin khủng {n} mAh", 1), ("Pin dung lượng cao {n}mAh", 2)],
    "scr": [("Màn hình: {x} inch", 0), ("Màn hình {x}\" AMOLED", 0), ("Kích thước màn hình {x} inches", 0), ("Màn {x} inch FHD+", 0),
            ("Màn hình {xc} inch", 0), ("Màn hình cảm ứng {x} inch", 1), ("Display {x}\"", 1), ("Màn hình rộng {x} inch", 2)],
    "cam": [("Camera sau: {n}MP", 0), ("Camera chính {n} MP", 0), ("Camera {n}MP", 0), ("Cảm biến {n}MP", 0),
            ("Camera sau chính {n} MP", 1), ("Độ phân giải camera: {n}MP", 1), ("Camera góc rộng chính {n}MP", 2)],
    "pow": [("Công suất: {n}W", 0), ("Công suất {n} W", 0), ("Công suất tối đa {n}W", 0), ("Công suất định mức: {n} W", 0),
            ("Công suất hoạt động {n}W", 1), ("Điện năng tiêu thụ: {n}W", 1), ("Công suất danh định {n} W", 2)],
    "vol": [("Dung tích: {n}ml", 0), ("Dung tích {l} lít", 0), ("Thể tích {n} ml", 0), ("Chai {n}ml", 0), ("Dung tích: {l}L", 0),
            ("Dung tích thực {n} ml", 1), ("Dung tích chứa {l} lít", 1), ("Thể tích chứa {n}ml", 2)],
}
# lines that carry numbers but none of the specs of this product (the rules often read them anyway)
DISTRACTORS = {
    "phone": ["Sạc nhanh {w}W", "Camera trước {f}MP", "Trọng lượng: {g} g", "Kích thước: {d}", "Hỗ trợ thẻ nhớ tới {sd}GB", "Tần số quét {hz}Hz"],
    "laptop": ["Pin {wh}Wh", "Trọng lượng: {kg} kg", "Sạc {w}W USB-C", "Cổng USB 3.2", "Webcam {wc}MP", "Hỗ trợ RAM tối đa {rm}GB"],
    "powerbank": ["Tương thích điện thoại có màn hình {x} inch", "Sạc đầy pin điện thoại {k} lần", "Trọng lượng: {g} g"],
    "camera": ["Quay video {res}", "Pin quay liên tục {h} giờ", "Trọng lượng: {g} g"],
    "watch": ["Dây đeo {mm}mm", "Chống nước {atm} ATM"],
    "storage": ["Tốc độ đọc {spd} MB/s", "Kích thước: {d}"],
    "kitchen": ["Điện áp: 220V", "Dây nguồn dài {cm} cm", "Trọng lượng: {kg} kg"],
    "appliance": ["Điện áp: 220V", "Diện tích phù hợp {m2} m2", "Trọng lượng: {kg} kg", "Độ ồn {db} dB"],
    "liquid": ["Hạn sử dụng: 36 tháng", "Thùng 24 chai", "Mã vạch: {code}"],
    "other": ["Kích thước: {d}", "Trọng lượng: {kg} kg", "Mã vạch: {code}", "Chiều dài {inch} inch", "Dùng cho điện thoại {x} inch",
              "Tương thích pin {k}000mAh", "Bộ {k} món"],
}
DESC_KEYS = {"phone": ["ramsto", "bat", "scr", "cam"], "laptop": ["ramsto", "scr"], "powerbank": ["bat", "pow"], "camera": ["cam", "scr"],
             "watch": ["scr", "bat"], "storage": ["sto"], "kitchen": ["pow", "vol"], "appliance": ["pow"], "liquid": ["vol"], "other": []}
KEY_NAME = {"ram": "ram_gb", "sto": "storage_gb", "bat": "battery_mah", "scr": "screen_inch", "cam": "camera_mp", "pow": "power_w", "vol": "volume_ml"}


def _fill_distractor(t, rnd):
    vals = {"w": rnd.choice([18, 25, 33, 45, 65, 67, 120]), "f": rnd.choice([8, 12, 16, 32]), "g": rnd.choice([150, 172, 190, 205, 240]),
            "d": f"{rnd.uniform(5, 30):.1f} x {rnd.uniform(5, 30):.1f} x {rnd.uniform(0.5, 10):.1f} cm", "sd": rnd.choice([256, 512, 1024]),
            "hz": rnd.choice([90, 120, 144]), "wh": rnd.choice([42, 56, 70, 99]), "kg": f"{rnd.uniform(0.3, 9):.1f}".replace(".", ","),
            "wc": rnd.choice([1, 2, 5]), "rm": rnd.choice([32, 64]), "x": rnd.choice(["6.1", "6.7", "6,5"]), "k": rnd.choice([2, 3, 4, 5]),
            "res": rnd.choice(["4K 60fps", "1080p", "5.3K"]), "h": rnd.choice([2, 3, 5]), "mm": rnd.choice([20, 22, 41, 45]),
            "atm": rnd.choice([3, 5, 10]), "spd": rnd.choice([540, 1050, 2000]), "cm": rnd.choice([80, 100, 120]),
            "m2": rnd.choice([20, 30, 45]), "db": rnd.choice([32, 45, 60]), "code": str(rnd.randrange(10 ** 12, 10 ** 13)),
            "inch": rnd.choice([8, 10, 12, 24])}
    return t.format(**vals)


def _spec_values(kind, specs, rnd):
    """The values a product of this kind states: its curated specs when the database has them, else plausible ones."""
    def has(key, choices):
        try:
            v = float(specs.get(key)) if specs and specs.get(key) else None
        except ValueError:
            v = None
        return v if v else float(rnd.choice(choices))
    return {
        "ram": has("ram_gb", [4, 6, 8, 12, 16] if kind == "phone" else [8, 16, 32]),
        "sto": has("storage_gb", [64, 128, 256, 512] if kind in ("phone",) else [256, 512, 1024, 2048]),
        "bat": has("battery_mah", [10000, 20000] if kind == "powerbank" else [300, 450] if kind == "watch" else [4000, 4500, 5000, 6000]),
        "scr": has("screen_inch", [1.4, 1.9] if kind == "watch" else [6.1, 6.5, 6.7] if kind == "phone" else [2.0, 3.0] if kind == "camera" else [13.3, 14, 15.6]),
        "cam": has("camera_mp", [24, 26, 45] if kind == "camera" else [12, 48, 50, 64, 108]),
        "pow": has("power_w", [20, 22, 65] if kind == "powerbank" else [600, 1000, 1500, 2000] if kind == "kitchen" else [9, 45, 60, 900, 1200]),
        "vol": has("volume_ml", [1500, 1800, 2000] if kind == "kitchen" else [100, 250, 330, 500, 1000]),
    }


def _surface(key, v, rnd, held, extra=None):
    form = _form(DESC_FORMS[key], rnd, held)
    if key == "sto":
        s = f"{int(v // 1024)}TB" if v >= 1024 else f"{int(v)}GB"
        return form.format(s=s)
    if key == "ramsto":
        r, s = extra
        return form.format(r=int(r), s=f"{int(s // 1024)}TB" if s >= 1024 else f"{int(s)}GB")
    if key == "scr":
        return form.format(x=f"{v:g}", xc=f"{v:g}".replace(".", ","))
    if key == "bat":
        return form.format(n=int(v), dot=f"{int(v):,}".replace(",", "."))
    if key == "vol":
        return form.format(n=int(v), l=f"{v / 1000:g}".replace(".", "," if rnd.random() < 0.4 else "."))
    return form.format(n=int(v))


def make_description(p, kind, rnd, held):
    """(name, description, {key: value})."""
    name = re.sub(r"\s+", " ", UNIT_NUMBER.sub(" ", p["name"])).strip(" -")
    values = _spec_values(kind, p.get("specs") or {}, rnd)
    gold, lines = {}, []
    # names that state a spec ("iPhone 15 128GB", "Sữa rửa mặt 500ml"), and names whose numbers are no spec
    # ("Vali kéo 24 inch", "Mỏ lết 10 inch")
    if kind in ("phone", "laptop", "storage") and rnd.random() < 0.3:
        v = values["sto"]
        name += f" {int(v // 1024)}TB" if v >= 1024 else f" {int(v)}GB"
        gold["storage_gb"] = v
    elif kind in ("liquid", "kitchen") and rnd.random() < 0.3:
        name += f" {int(values['vol'])}ml"
        gold["volume_ml"] = values["vol"]
    elif kind == "other" and rnd.random() < 0.5 and not re.search(r"\d\s*(ml|l|lit)\b", normalize(p["name"])):
        name = p["name"]
    for key in DESC_KEYS[kind]:
        if key == "ramsto":
            if rnd.random() < 0.5:
                lines.append(_surface("ramsto", None, rnd, held, (values["ram"], values["sto"])))
            else:
                lines.append(_surface("ram", values["ram"], rnd, held))
                lines.append(_surface("sto", values["sto"], rnd, held))
            gold["ram_gb"], gold["storage_gb"] = values["ram"], values["sto"]
        else:
            if key == "vol" and kind == "kitchen" and rnd.random() < 0.4:
                continue  # not every appliance states a volume
            lines.append(_surface(key, values[key], rnd, held))
            gold[KEY_NAME[key]] = values[key]
    for t in rnd.sample(DISTRACTORS[kind], k=min(len(DISTRACTORS[kind]), rnd.choice([1, 2, 3]))):
        # the front camera before the main one: "Camera trước 12MP, camera sau 48MP"
        lines.insert(0 if "trước" in t else rnd.randrange(len(lines) + 1), _fill_distractor(t, rnd))
    brand = (p.get("specs") or {}).get("brand") or p.get("brand")
    if brand:
        lines.insert(0, f"Thương hiệu: {brand}")
    # how sellers lay it out: one spec per line, a sentence, several per line, a title line, a bare block
    style = rnd.choice(["bullet", "dot", "plain", "prose", "prose", "grouped", "grouped", "title", "colon"])

    def low(line):
        return line[0].lower() + line[1:] if rnd.random() < 0.7 else line

    if style == "prose":
        verb = rnd.choice(["trang bị", "sở hữu", "có", "với", "nổi bật với", "được trang bị"])
        body = f"{name} {verb} " + ", ".join(low(l) for l in lines) + rnd.choice([".", "!", ". Hàng mới 100%."])
    elif style == "grouped":
        sep = rnd.choice([", ", " - ", " | ", "; ", ". "])
        chunks, k = [], 0
        while k < len(lines):
            n = rnd.choice([2, 3])
            chunks.append(sep.join(lines[k:k + n]))
            k += n
        body = "\n".join(rnd.choice(["", "- ", "• "]) + c for c in chunks)
    elif style == "title":
        sep = rnd.choice([" - ", " | ", ", ", " / "])
        body = f"{name}{sep}" + sep.join(l.split(": ")[-1] for l in lines) + rnd.choice(["", ". Chính hãng.", sep + "Màu đen"])
    elif style == "colon":
        body = rnd.choice(["THÔNG SỐ\n", "Thông số kỹ thuật:\n", ""]) + "\n".join(lines)
    else:
        mark = {"bullet": "- ", "dot": "• ", "plain": ""}[style]
        body = "THÔNG TIN SẢN PHẨM\n" + "\n".join(mark + l for l in lines)
    tail = rnd.choice(["", "\n\nCAM KẾT CỦA SHOP\n- Hàng chính hãng, bảo hành 12 tháng\n- Đổi trả trong 7 ngày",
                       "\n\nBảo hành 24 tháng. Giao hàng toàn quốc.", "\n\nĐóng gói cẩn thận, đổi trả nếu lỗi."])
    return name, f"{name}.\n\n{body}{tail}", gold


def descriptions(products, seed=11, per_product=2, test_share=0.2):
    """{train, val, test_seen, test_unseen}: [{name, description, specs, kind, product}]."""
    rnd = random.Random(seed)
    ids = sorted({p["id"] for p in products})
    rnd.shuffle(ids)
    n_test = int(len(ids) * test_share)
    test_ids, val_ids = set(ids[:n_test]), set(ids[n_test:n_test + n_test // 2])
    out = {"train": [], "val": [], "test_seen": [], "test_unseen": []}
    for p in products:
        kind = kind_of(p["category"], p["parent"], p["name"])
        split = "test" if p["id"] in test_ids else "val" if p["id"] in val_ids else "train"
        # the products with specs (electronics, appliances) get more variants: the rare cases matter
        n = per_product * (2 if kind != "other" else 1)
        for k in range(n):
            held = (1 if split == "test" else 2 if split == "val" else 0) if k % 2 == 1 else 0
            name, desc, gold = make_description(p, kind, rnd, held)
            row = {"name": name, "description": desc, "specs": gold, "kind": kind, "product": p["id"]}
            out["test_unseen" if held == 1 else "test_seen" if split == "test" else split].append(row)
    return out


def log_bucket(v):
    return "z" if v <= 0 else str(int(math.floor(math.log10(v))))
