"""Shoppi's own language models, trained on the catalogue (train_from_db.py nlu specs), CPU only, scikit-learn.

1. Understanding a buyer's question (models/nlu.joblib)
     category   TF-IDF (words + character n-grams) + logistic regression: the leaf category asked for, or NONE
                (an order, a policy question, small talk)
     slots      every number of the question is classified from its context (the words around it, its size, its unit):
                RAM / storage / battery / camera / screen / maximum, minimum or approximate price / nothing;
                a fixed reader then turns "5 nghin mah", "1tr5", "2 tb" into values
     prefs      what the buyer cares about without a number ("pin trau", "choi game"): one logistic regression per need
2. Reading the specs of a product description (models/specs.joblib)
     the same number classifier, with the words of the line and the kind of product: RAM / storage / battery /
     screen / camera / power / volume / nothing ("Camera trước 12MP" is not the main camera, "Sạc nhanh 33W" is not
     the phone's power, "tương thích 6.7 inch" is not the screen of a case)

Each model is compared with the backend's rules (nlu_rules) on data it never saw. The way to combine them (rules
alone, model alone, rules then the model for what they missed, the model first) is chosen on a validation set and
stored with the model: the backend follows it, so a model that does not beat the rules is never used.
"""
import os
import re
import threading
import time

import joblib
import numpy as np
from sklearn.feature_extraction import DictVectorizer
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.multiclass import OneVsRestClassifier
from sklearn.pipeline import FeatureUnion, Pipeline
from sklearn.preprocessing import MultiLabelBinarizer

from . import nlu_data, nlu_rules
from .lexicon import normalize

HERE = os.path.dirname(os.path.abspath(__file__))
NLU_PATH = os.environ.get("NLU_MODEL_PATH", os.path.join(HERE, "..", "models", "nlu.joblib"))
SPECS_PATH = os.environ.get("SPECS_MODEL_PATH", os.path.join(HERE, "..", "models", "specs.joblib"))

Q_LABELS = {"RAM": "ram_gb", "STO": "storage_gb", "BAT": "battery_mah", "CAM": "camera_mp", "SCR": "screen_inch",
            "PMAX": "price_max", "PMIN": "price_min", "PAROUND": "price_around"}
D_LABELS = {"RAM": "ram_gb", "STO": "storage_gb", "BAT": "battery_mah", "CAM": "camera_mp", "SCR": "screen_inch",
            "POW": "power_w", "VOL": "volume_ml"}
KEY_LABEL = {**{v: k for k, v in Q_LABELS.items()}, **{v: k for k, v in D_LABELS.items()}}
PRICE_UNITS = {"trieu", "tr", "cu", "k", "nghin", "ngan"}
CUES = {"ram", "rom", "ssd", "bo", "nho", "trong", "o", "cung", "dung", "luong", "pin", "camera", "cam", "man", "hinh",
        "tu", "tren", "duoi", "toi", "thieu", "da", "it", "nhat", "luu", "tru", "chinh", "sau", "vien", "khong", "qua",
        "tam", "khoang", "gia", "re", "hon", "ngan", "sach"}
UNITS = {"gb", "g", "tb", "t", "giga", "mah", "k", "nghin", "ngan", "mp", "megapixel", "cham", "inch", "inches", "in", '"',
         "tr", "trieu", "cu", "w", "ml", "l", "lit"}
POLICIES = ("rules", "rules+model", "model+rules", "model")   # from the most to the least trust in the rules

_lock = threading.Lock()
_nlu = None
_specs = None


# ==================== numbers and their context ====================

def parse_number(w):
    if re.fullmatch(r"\d{1,3}(?:[.,]\d{3})+", w):
        return float(re.sub(r"[.,]", "", w))
    try:
        return float(w.replace(",", "."))
    except ValueError:
        return None


def candidates(lines):
    """(line index, token index) of every number."""
    return [(li, i) for li, toks in enumerate(lines) for i, w in enumerate(toks) if w[0].isdigit()]


def features(lines, li, i, kind_words=()):
    toks = lines[li]
    w = toks[i]
    v = parse_number(w) or 0.0
    whole = re.split(r"[.,]", w)[0]
    f = {"mag=" + nlu_data.log_bucket(v): 1, "len=" + str(min(len(whole), 6)): 1}
    if re.fullmatch(r"\d{1,3}(?:[.,]\d{3})+", w):
        f["thousands"] = 1
    elif re.search(r"[.,]", w):
        f["decimal"] = 1
    if len(w) <= 4:
        f["v=" + w] = 1
    for k in (1, 2, 3):
        f[f"n{k}=" + (toks[i + k] if i + k < len(toks) else "</s>")] = 1
    for k in (1, 2, 3, 4):
        f[f"p{k}=" + (toks[i - k] if i - k >= 0 else "<s>")] = 1
    f["p2p1=" + "_".join(toks[max(0, i - 2):i])] = 1
    f["n1n2=" + "_".join(toks[i + 1:i + 3])] = 1
    for t in toks[max(0, i - 6):i]:
        f["L=" + t] = 1
    for t in toks[i + 1:i + 4]:
        f["R=" + t] = 1
    for t in toks[:2]:
        f["S=" + t] = 1
    for t in kind_words:
        f["K=" + t] = 1
    f["first" if i == 0 else "pos=" + str(min(i, 6))] = 1
    # "8/256", "8 + 128": the first number of a pair is usually the RAM
    if i + 2 < len(toks) and toks[i + 1] in ("/", "+") and toks[i + 2][0].isdigit():
        f["pair_first"] = 1
    if i >= 2 and toks[i - 1] in ("/", "+") and toks[i - 2][0].isdigit():
        f["pair_second"] = 1
    return f


def read_value(label, toks, i):
    """The value of a number classified as `label`: units read from the next words."""
    w = toks[i]
    n = parse_number(w)
    if n is None:
        return None
    nxt = toks[i + 1] if i + 1 < len(toks) else ""
    if label == "STO" and nxt in ("tb", "t", "tera"):
        return n * 1024
    if label == "BAT" and nxt in ("k", "nghin", "ngan"):
        return n * 1000
    if label == "VOL" and nxt in ("l", "lit"):
        return n * 1000
    if label in ("PMAX", "PMIN", "PAROUND"):
        unit = nxt if nxt in PRICE_UNITS else None
        value = nlu_rules.amount(w, unit)
        # "1tr5", "2 trieu 2": the digit after the unit is the tenth
        if unit in ("tr", "trieu", "cu") and i + 2 < len(toks) and re.fullmatch(r"\d", toks[i + 2]):
            value += int(toks[i + 2]) * 100_000
        return value
    return n


def span(toks, i):
    """The words of a number to drop from the question before the keyword search: "ram 8 g", "man hinh 6.7 inch"."""
    a, b = i, i
    while a > 0 and i - a < 3 and toks[a - 1] in CUES:
        a -= 1
    while b + 1 < len(toks) and b - i < 2 and (toks[b + 1] in UNITS or (toks[b] in ("tr", "trieu") and re.fullmatch(r"\d", toks[b + 1]))):
        b += 1
    return toks[a:b + 1]


def predict_numbers(model, lines, kind_words=()):
    """[(label, value, probability, line, token)] for every number not classified as nothing."""
    cands = candidates(lines)
    if not cands:
        return []
    X = model["vec"].transform([features(lines, li, i, kind_words) for li, i in cands])
    proba = model["clf"].predict_proba(X)
    classes = list(model["clf"].classes_)
    out = []
    for (li, i), p in zip(cands, proba):
        k = int(np.argmax(p))
        if classes[k] != "O":
            out.append((classes[k], read_value(classes[k], lines[li], i), float(p[k]), li, i))
    return out


def gather(found, labels):
    """{key: value}, the most likely number per label; prices joined into a range."""
    best = {}
    for label, value, prob, li, i in found:
        if value is not None and (label not in best or prob > best[label][1]):
            best[label] = (value, prob, li, i)
    out = {}
    for label, (value, _, _, _) in best.items():
        if label not in ("PMAX", "PMIN", "PAROUND"):
            out[labels[label]] = value
    if "PMIN" in best or "PMAX" in best:
        if "PMIN" in best:
            out["price_min"] = best["PMIN"][0]
        if "PMAX" in best:
            out["price_max"] = best["PMAX"][0]
    elif "PAROUND" in best:
        out["price_min"], out["price_max"] = best["PAROUND"][0] * 0.7, best["PAROUND"][0] * 1.3
    return out


def _fix_range_unit(found, lines):
    """"tu 1 den 2 trieu": the minimum without a unit takes the maximum's."""
    by = {f[0]: f for f in found}
    if "PMIN" in by and "PMAX" in by:
        _, vmin, pmin, li, i = by["PMIN"]
        toks = lines[li]
        has_unit = i + 1 < len(toks) and toks[i + 1] in PRICE_UNITS
        _, vmax, _, lj, j = by["PMAX"]
        unit = lines[lj][j + 1] if j + 1 < len(lines[lj]) and lines[lj][j + 1] in PRICE_UNITS else None
        if not has_unit and unit:
            found = [f if f[0] != "PMIN" else ("PMIN", nlu_rules.amount(toks[i], unit), pmin, li, i) for f in found]
    return found


def pick_c(lines, labels, kinds, predict_val, gold_val, rules_val, grid=(0.5, 1.0, 2.0, 4.0)):
    """The regularisation of the number classifier chosen on the validation set (best F1 of any way of joining)."""
    best, scores = None, {}
    for C in grid:
        m = fit_numbers(lines, labels, kinds, C)
        preds = predict_val(m)
        scores[C] = max(prf(gold_val, [combine(r, p, pol) for r, p in zip(rules_val, preds)])["f1"] for pol in POLICIES)
        if best is None or scores[C] > scores[best["C"]] + 1e-9:
            best = m
    return best, scores


def fit_numbers(rows_lines, rows_labels, kind_words_rows, C=1.0):
    X, y = [], []
    for lines, labels, kw in zip(rows_lines, rows_labels, kind_words_rows):
        for (li, i), lab in zip(candidates(lines), labels):
            X.append(features(lines, li, i, kw))
            y.append(lab)
    vec = DictVectorizer()
    clf = LogisticRegression(C=C, max_iter=3000)
    clf.fit(vec.fit_transform(X), y)
    return {"vec": vec, "clf": clf, "C": C}


# ==================== gold labels of the numbers (from the generator's values) ====================

def label_numbers(lines, gold, labels_map, kind=None):
    """The label of every number of a generated text, from the values it states (first match per key)."""
    want = {}
    for key, v in gold.items():
        if key in ("price_min", "price_max"):
            continue
        want[KEY_LABEL[key]] = v
    out = []
    used = set()
    pmin, pmax = gold.get("price_min"), gold.get("price_max")
    around = pmin is not None and pmax is not None and abs(pmax / pmin - 13 / 7) < 1e-3
    cands = candidates(lines)
    # "camera truoc 12mp" first then "camera sau 48mp": the value decides; two equal values: the first one
    for li, i in cands:
        lab = "O"
        toks = lines[li]
        for L, v in want.items():
            # every place the value is written counts ("256GB" in the name and in the body), not only the first
            r = read_value(L, toks, i)
            if r is not None and abs(r - v) <= 1e-6 * max(1, v) and _plausible(L, toks, i):
                lab = L
                break
        if lab == "O" and (pmin is not None or pmax is not None):
            for L in ("PAROUND",) if around else ("PMIN", "PMAX"):
                target = (pmin / 0.7) if L == "PAROUND" else pmin if L == "PMIN" else pmax
                if target is None or L in used:
                    continue
                r = read_value(L, toks, i)
                # the minimum of "tu 1 den 2 trieu" has no unit of its own
                if r is not None and (abs(r - target) <= 0.011 * target or (L == "PMIN" and _unitless_match(toks, i, target))):
                    lab = L
                    break
        if lab in ("PMIN", "PMAX", "PAROUND"):
            used.add(lab)
        out.append(lab)
    return out


PLAUSIBLE_UNIT = {"RAM": {"gb", "g", "giga", "/", "+", "ram"}, "STO": {"gb", "g", "tb", "t", "giga", "ssd", "rom", "bo", "nvme", "tera"},
                  "BAT": {"mah", "k", "nghin", "ngan"}, "CAM": {"mp", "megapixel", "cham"}, "SCR": {"inch", "inches", "in", '"'},
                  "POW": {"w"}, "VOL": {"ml", "l", "lit"}}
PLAUSIBLE_CUE = {"RAM": {"ram"}, "STO": {"rom", "ssd", "nho", "cung", "luong", "tru"}, "BAT": {"pin"}, "CAM": {"camera", "cam"},
                 "SCR": {"hinh", "man"}, "POW": {"suat"}, "VOL": {"tich"}}


def _plausible(L, toks, i):
    """A number equal to the value is that spec only when its unit or its cue word says so ("iphone 13" is not 13 GB)."""
    nxt = toks[i + 1] if i + 1 < len(toks) else ""
    prev = toks[i - 1] if i else ""
    return nxt in PLAUSIBLE_UNIT[L] or prev in PLAUSIBLE_CUE[L]


def _unitless_match(toks, i, target):
    n = parse_number(toks[i])
    return n is not None and any(abs(n * m - target) <= 0.011 * target for m in (1_000_000, 1000))


# ==================== evaluation ====================

def _close(a, b):
    return abs(a - b) <= max(0.011 * abs(b), 1e-6)


def prf(golds, preds):
    tp = fp = fn = 0
    exact = 0
    for g, p in zip(golds, preds):
        ok = {k for k in g if k in p and _close(float(p[k]), float(g[k]))}
        tp += len(ok)
        fp += len([k for k in p if k not in ok])
        fn += len([k for k in g if k not in ok])
        exact += int(len(ok) == len(g) == len(p))
    pr = tp / (tp + fp) if tp + fp else 1.0
    rc = tp / (tp + fn) if tp + fn else 1.0
    return {"precision": pr, "recall": rc, "f1": 2 * pr * rc / (pr + rc) if pr + rc else 0.0, "exact": exact / max(1, len(golds))}


def combine(rules, model, policy):
    if policy == "rules":
        return dict(rules)
    if policy == "model":
        return dict(model)
    if policy == "rules+model":
        out = dict(model)
        out.update(rules)
        # a price is one range: the rules' when they read one
        if "price_min" in rules or "price_max" in rules:
            out.pop("price_min", None), out.pop("price_max", None)
            out.update({k: v for k, v in rules.items() if k.startswith("price")})
        return out
    out = dict(rules)
    out.update(model)
    if "price_min" in model or "price_max" in model:
        for k in ("price_min", "price_max"):
            if k not in model:
                out.pop(k, None)
    return out


def choose_policy(golds, rules_preds, model_preds):
    """The way of combining with the best F1 on the validation set; the rules unless something beats them by 1 point."""
    scores = {p: prf(golds, [combine(r, m, p) for r, m in zip(rules_preds, model_preds)]) for p in POLICIES}
    top = max(scores[p]["f1"] for p in POLICIES)
    # the validation phrasings are few (a couple per slot): differences under 2.5 points between two ways of joining
    # are within what changes from one set of phrasings to another, so the policy trusting the rules most wins there
    best = next(p for p in POLICIES if scores[p]["f1"] >= top - 0.025)
    if scores[best]["f1"] < scores["rules"]["f1"] + 0.01:
        best = "rules"
    return best, scores


# ==================== 1. the question model ====================

def _text_pipeline(C=10.0, char=(2, 5)):
    return Pipeline([
        ("tfidf", FeatureUnion([
            ("words", TfidfVectorizer(ngram_range=(1, 2), sublinear_tf=True, min_df=1)),
            ("chars", TfidfVectorizer(analyzer="char_wb", ngram_range=char, sublinear_tf=True, min_df=2)),
        ])),
        ("clf", LogisticRegression(C=C, max_iter=3000)),
    ])


def _query_lines(text):
    return [sum(nlu_data.tokens(text), [])]


def without_spans(lines, spans):
    """The question without its numbers and their words ("pin 5000 mah" is a requirement, not "pin trau")."""
    drop = set()
    for li, i in spans:
        toks = lines[li]
        a, b = i, i
        while a > 0 and i - a < 3 and toks[a - 1] in CUES:
            a -= 1
        while b + 1 < len(toks) and b - i < 2 and toks[b + 1] in UNITS:
            b += 1
        drop.update((li, k) for k in range(a, b + 1))
    return " ".join(w for li, toks in enumerate(lines) for k, w in enumerate(toks) if (li, k) not in drop)


def train_queries(data, categories):
    """data: nlu_data.queries(); categories: {name: {id, parent}}. Returns (model, report)."""
    t0 = time.time()
    train = data["train"]
    texts = [normalize(r["text"]) for r in train]
    cat = _text_pipeline()
    cat.fit(texts, [r["category"] for r in train])

    lines = [_query_lines(r["text"]) for r in train]
    labels = [label_numbers(l, r["slots"], Q_LABELS) for l, r in zip(lines, train)]
    val = data["val"]
    rules_val = [nlu_rules.query_rules(r["text"]) for r in val]
    numbers, c_scores = pick_c(lines, labels, [()] * len(lines),
                               lambda m: [gather(_fix_range_unit(predict_numbers(m, l), l), Q_LABELS) for l in (_query_lines(r["text"]) for r in val)],
                               [r["slots"] for r in val], [x["slots"] for x in rules_val])
    pref_texts = [without_spans(l, [c for c, lab in zip(candidates(l), labs) if lab != "O"]) for l, labs in zip(lines, labels)]

    mlb = MultiLabelBinarizer(classes=sorted(nlu_data.PREF_FORMS))
    Y = mlb.fit_transform([r["prefs"] for r in train])
    # words only (1-3): "laptop choi game" is a need, "may choi game" is a product; character n-grams blur that
    prefs = Pipeline([
        ("tfidf", TfidfVectorizer(ngram_range=(1, 3), sublinear_tf=True)),
        ("clf", OneVsRestClassifier(LogisticRegression(C=10.0, max_iter=3000))),
    ])
    prefs.fit(pref_texts, Y)
    model = {"category": cat, "prefs": prefs, "prefs_labels": list(mlb.classes_), "numbers": numbers,
             "categories": categories, "trained_at": time.strftime("%Y-%m-%dT%H:%M:%S"), "samples": len(train)}

    # the threshold above which the category is trusted, and the way to join slots with the rules: on validation
    val_pred = [parse_with(model, r["text"]) for r in val]
    model["threshold"] = _best_threshold([r["category"] for r in val], val_pred)
    model["policy"], val_scores = choose_policy([r["slots"] for r in val], [x["slots"] for x in rules_val], [p["slots"] for p in val_pred])
    model["prefs_policy"], _ = choose_policy([{k: 1 for k in r["prefs"]} for r in val], [{k: 1 for k in x["prefs"]} for x in rules_val],
                                            [{k: 1 for k in p["prefs"]} for p in val_pred])
    model["seconds"] = round(time.time() - t0, 1)
    model["C"] = numbers["C"]
    return model, {"validation": {k: v for k, v in val_scores.items()}, "policy": model["policy"], "C": c_scores,
                   "prefs_policy": model["prefs_policy"], "threshold": model["threshold"]}


def _best_threshold(golds, preds):
    """The lowest probability at which the category is right at least 90% of the time on validation."""
    best = 0.9
    for t in np.arange(0.2, 0.95, 0.05):
        sel = [(g, p) for g, p in zip(golds, preds) if p["category"]["prob"] >= t and p["category"]["name"] != "NONE"]
        if len(sel) >= 20 and sum(g == p["category"]["name"] for g, p in sel) / len(sel) >= 0.9:
            return round(float(t), 2)
    return best


def parse_with(model, text):
    norm = normalize(text)
    proba = model["category"].predict_proba([norm])[0]
    classes = model["category"].classes_
    order = np.argsort(-proba)
    top = [{"name": classes[k], "prob": float(proba[k])} for k in order[:3]]
    none = float(proba[list(classes).index("NONE")]) if "NONE" in classes else 0.0
    lines = _query_lines(text)
    found = _fix_range_unit(predict_numbers(model["numbers"], lines), lines)
    slots = gather(found, Q_LABELS)
    strip = [" ".join(span(lines[li], i)) for label, value, prob, li, i in found if value is not None]
    pp = model["prefs"].predict_proba([without_spans(lines, [(li, i) for _, value, _, li, i in found if value is not None])])[0]
    prefs = [k for k, p in zip(model["prefs_labels"], pp) if p >= 0.5]
    best = top[0]
    info = model["categories"].get(best["name"], {})
    return {"category": {"name": best["name"], "prob": best["prob"], "id": info.get("id"), "parent": info.get("parent")},
            "top": top, "none": none, "slots": slots, "prefs": prefs, "strip": strip}


def keyword_category(text, index):
    """The category of the best keyword match among the products, as the chatbot's search would find it."""
    words = [w for w in normalize(text).split() if len(w) > 1 and w not in KEYWORD_STOP and not w[0].isdigit()]
    if not words:
        return "NONE"
    best, best_score = None, 0
    for name_words, category, sold in index:
        matched = sum(1 for w in words if w in name_words)
        if matched * 2 < len(words) or not matched:
            continue
        score = matched * 2 + (2 if words[0] in name_words else 0)
        if score > best_score:
            best, best_score = category, score
    return best or "NONE"


KEYWORD_STOP = set("tim mua shop co khong ko k cho minh xem can goi y voi ban tu van giup con hang gia bao nhieu nao tot "
                   "muon kiem loai ngon dang oi a ad duoi tren tam khoang re hon thoi trieu tr nghin ngan cu loai the "
                   "nhe nha va de la di gi j mk dc vs".split())


def evaluate_queries(model, sets, product_index):
    """Scores on each test set: category (keyword search / model / both), slots and preferences (rules / model / policy)."""
    report = {}
    for name, rows in sets.items():
        if not rows:
            continue
        preds = [parse_with(model, r["text"]) for r in rows]
        rules = [nlu_rules.query_rules(r["text"]) for r in rows]
        golds = [r["category"] for r in rows]
        kw = [keyword_category(r["text"], product_index) for r in rows]
        t = model["threshold"]
        both = [p["category"]["name"] if p["category"]["prob"] >= t else k for p, k in zip(preds, kw)]
        conf = [(g, p) for g, p in zip(golds, preds) if p["category"]["prob"] >= t]
        parents = {n: c.get("parent") for n, c in model["categories"].items()}
        cat = {
            "keyword": float(np.mean([a == b for a, b in zip(kw, golds)])),
            "model": float(np.mean([p["category"]["name"] == g for p, g in zip(preds, golds)])),
            "modelTop3": float(np.mean([g in [x["name"] for x in p["top"]] for p, g in zip(preds, golds)])),
            "modelIndustry": float(np.mean([parents.get(p["category"]["name"], p["category"]["name"]) == parents.get(g, g) for p, g in zip(preds, golds)])),
            "combined": float(np.mean([a == b for a, b in zip(both, golds)])),
            "confidentShare": len(conf) / len(rows),
            "confidentAccuracy": float(np.mean([g == p["category"]["name"] for g, p in conf])) if conf else 0.0,
        }
        gold_slots = [{k: float(v) for k, v in r["slots"].items()} for r in rows]
        slots = {p: prf(gold_slots, [combine(r["slots"], m["slots"], p) for r, m in zip(rules, preds)]) for p in POLICIES}
        gold_prefs = [{k: 1 for k in r["prefs"]} for r in rows]
        prefs = {p: prf(gold_prefs, [combine({k: 1 for k in r["prefs"]}, {k: 1 for k in m["prefs"]}, p) for r, m in zip(rules, preds)])
                 for p in POLICIES}
        misses = [{"text": r["text"], "gold": r["slots"], "rules": x["slots"], "model": p["slots"]}
                  for r, x, p in zip(rows, rules, preds)
                  if prf([{k: float(v) for k, v in r["slots"].items()}], [combine(x["slots"], p["slots"], model["policy"])])["exact"] < 1][:12]
        report[name] = {"n": len(rows), "category": cat, "slots": slots, "prefs": prefs, "withSlots": sum(1 for r in rows if r["slots"]),
                        "misses": misses}
    return report


# ==================== 2. the description model ====================

def _desc_lines(name, description):
    return nlu_data.tokens((name or "") + "\n" + (description or ""))


def _kind_words(lines):
    # the product's first words ("dien thoai", "vali"): tried, the model learnt brand names instead ("apple" -> nothing)
    return ()


def train_specs(data):
    t0 = time.time()
    train = data["train"]
    lines = [_desc_lines(r["name"], r["description"]) for r in train]
    labels = [label_numbers(l, r["specs"], D_LABELS) for l, r in zip(lines, train)]
    val = data["val"]
    rules_val = [nlu_rules.spec_rules(r["name"], r["description"]) for r in val]
    val_lines = [_desc_lines(r["name"], r["description"]) for r in val]
    numbers, c_scores = pick_c(lines, labels, [_kind_words(l) for l in lines],
                               lambda m: [gather(predict_numbers(m, l, _kind_words(l)), D_LABELS) for l in val_lines],
                               [r["specs"] for r in val], rules_val)
    model = {"numbers": numbers, "C": numbers["C"], "trained_at": time.strftime("%Y-%m-%dT%H:%M:%S"), "samples": len(train)}
    preds = [extract_with(model, r["name"], r["description"])["specs"] for r in val]
    rules = [nlu_rules.spec_rules(r["name"], r["description"]) for r in val]
    model["policy"], scores = choose_policy([r["specs"] for r in val], rules, preds)
    model["seconds"] = round(time.time() - t0, 1)
    return model, {"validation": scores, "policy": model["policy"], "C": c_scores}


def extract_with(model, name, description):
    lines = _desc_lines(name, description)
    found = predict_numbers(model["numbers"], lines, _kind_words(lines))
    return {"specs": {k: (int(v) if float(v).is_integer() else round(v, 2)) for k, v in gather(found, D_LABELS).items()}}


def evaluate_specs(model, sets):
    report = {}
    for name, rows in sets.items():
        if not rows:
            continue
        preds = [extract_with(model, r["name"], r["description"])["specs"] for r in rows]
        rules = [nlu_rules.spec_rules(r["name"], r["description"]) for r in rows]
        golds = [{k: float(v) for k, v in r["specs"].items()} for r in rows]
        scores = {p: prf(golds, [combine(r, m, p) for r, m in zip(rules, preds)]) for p in POLICIES}
        per_key = {}
        for key in D_LABELS.values():
            g = [{key: x[key]} if key in x else {} for x in golds]
            per_key[key] = {p: prf(g, [{key: c[key]} if key in c else {} for c in (combine(r, m, p) for r, m in zip(rules, preds))])["f1"]
                            for p in ("rules", "model", model["policy"])}
        misses = [{"name": r["name"], "gold": r["specs"], "rules": ru, "model": m} for r, ru, m in zip(rows, rules, preds)
                  if prf([{k: float(v) for k, v in r["specs"].items()}], [combine(ru, m, model["policy"])])["exact"] < 1][:10]
        report[name] = {"n": len(rows), "scores": scores, "perKey": per_key, "misses": misses}
    return report


# ==================== serving ====================

def load():
    global _nlu, _specs
    with _lock:
        if _nlu is None and os.path.exists(NLU_PATH):
            _nlu = joblib.load(NLU_PATH)
        if _specs is None and os.path.exists(SPECS_PATH):
            _specs = joblib.load(SPECS_PATH)
    return _nlu, _specs


def reload():
    global _nlu, _specs
    with _lock:
        _nlu = _specs = None
    return load()


def save(nlu_model=None, specs_model=None):
    global _nlu, _specs
    os.makedirs(os.path.dirname(NLU_PATH), exist_ok=True)
    with _lock:
        if nlu_model is not None:
            joblib.dump(nlu_model, NLU_PATH)
            _nlu = nlu_model
        if specs_model is not None:
            joblib.dump(specs_model, SPECS_PATH)
            _specs = specs_model


def info():
    q, s = load()
    out = {"queries": {"trained": q is not None}, "specs": {"trained": s is not None}}
    if q is not None:
        out["queries"].update({k: q.get(k) for k in ("trained_at", "samples", "policy", "prefs_policy", "threshold", "report")})
        out["queries"]["categories"] = len(q["categories"])
    if s is not None:
        out["specs"].update({k: s.get(k) for k in ("trained_at", "samples", "policy", "report")})
    return out


def parse(text):
    q, _ = load()
    if q is None:
        return None
    out = parse_with(q, text)
    out.update({"policy": q["policy"], "prefsPolicy": q["prefs_policy"], "threshold": q["threshold"]})
    return out


def extract(name, description):
    _, s = load()
    if s is None:
        return None
    out = extract_with(s, name, description)
    out["policy"] = s["policy"]
    return out
