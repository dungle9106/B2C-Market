"""Sentiment experiment (Tích cực / Trung lập / Tiêu cực) on real Vietnamese product reviews, for the project report.

Data: "Vietnamese Electronics Product Reviews" (Hugging Face p-storm/vietnamese-electronics-product-reviews, Apache-2.0):
  - Điện Máy Xanh, 24 930 reviews  -> train (85%) / validation (15%), stratified
  - Thế Giới Di Động, 7 169 reviews -> test: another website, never seen. The reviews also posted word for word on
    Điện Máy Xanh (the two sites belong to one company) are removed from the test, or the test would leak.
Label from the stars the buyer gave: 1-2 NEGATIVE, 3 NEUTRAL, 4-5 POSITIVE. The models read only the text.

Compared (every setting chosen on validation macro-F1, never on the test):
  - always POSITIVE (the majority class): what accuracy alone would hide
  - keyword lexicon (app/lexicon.py, the rules the platform had): polarity with thresholds tuned on validation
  - Multinomial Naive Bayes on word TF-IDF
  - Logistic Regression on word + character TF-IDF
  - Linear SVM on word + character TF-IDF
Reported: accuracy, macro-F1, precision / recall / F1 per class, confusion matrix, 95% bootstrap intervals, and the
same models on Shoppi's hand-written reviews (app/review_data.TEST). Also: the same algorithm trained only on Shoppi's
generated reviews (review_data.base_set), to show what the generated data is worth on real reviews.

PhoBERT (fine-tuned transformer) needs a GPU: ai-finetune/notebooks/phobert_sentiment.ipynb runs the same split on
Colab and writes ai-finetune/results/phobert_sentiment.json, which the report picks up.
"""
import os
import time
import urllib.request

import numpy as np
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import accuracy_score, confusion_matrix, f1_score, precision_recall_fscore_support
from sklearn.model_selection import train_test_split
from sklearn.naive_bayes import MultinomialNB
from sklearn.pipeline import FeatureUnion
from sklearn.svm import LinearSVC

from . import lexicon, review_data

HERE = os.path.dirname(os.path.abspath(__file__))
DATA_DIR = os.environ.get("PUBLIC_DATA_DIR", os.path.join(HERE, "..", "data", "public"))
DATASET = "p-storm/vietnamese-electronics-product-reviews"
FILES = {"dienmayxanh": "dienmayxanh/train-00000-of-00001.parquet", "thegioididong": "thegioididong/eval-00000-of-00001.parquet"}
LABELS = ["NEGATIVE", "NEUTRAL", "POSITIVE"]
LABEL_VI = {"NEGATIVE": "Tiêu cực", "NEUTRAL": "Trung lập", "POSITIVE": "Tích cực"}
SEED = 7


def label_of(stars: int) -> str:
    return "NEGATIVE" if stars <= 2 else "NEUTRAL" if stars == 3 else "POSITIVE"


def download() -> None:
    os.makedirs(DATA_DIR, exist_ok=True)
    for name, path in FILES.items():
        target = os.path.join(DATA_DIR, f"{name}.parquet")
        if not os.path.exists(target):
            print(f"Tải {DATASET}/{path} ...")
            urllib.request.urlretrieve(f"https://huggingface.co/datasets/{DATASET}/resolve/main/{path}", target)


def load() -> dict:
    """{train, val, test}: lists of (text, label); plus counts for the report."""
    import pandas as pd  # only the experiment needs pandas / pyarrow

    download()
    frames = {n: pd.read_parquet(os.path.join(DATA_DIR, f"{n}.parquet")) for n in FILES}

    def clean(df):
        out, seen = [], set()
        for text, stars in zip(df["text"], df["rating"]):
            text = (text or "").strip()
            key = lexicon.normalize(text)
            if len(key) < 3 or key in seen:
                continue
            seen.add(key)
            out.append((text, label_of(int(stars)), key))
        return out

    dmx, tgdd = clean(frames["dienmayxanh"]), clean(frames["thegioididong"])
    known = {k for _, _, k in dmx}
    test = [(t, y) for t, y, k in tgdd if k not in known]
    texts, labels = [t for t, _, _ in dmx], [y for _, y, _ in dmx]
    tr_x, va_x, tr_y, va_y = train_test_split(texts, labels, test_size=0.15, stratify=labels, random_state=SEED)
    return {"train": list(zip(tr_x, tr_y)), "val": list(zip(va_x, va_y)), "test": test,
            "raw": {"dienmayxanh": len(frames["dienmayxanh"]), "thegioididong": len(frames["thegioididong"])},
            "removedFromTest": len(tgdd) - len(test)}


# ---------- the models ----------

def _words():
    return TfidfVectorizer(preprocessor=lexicon.normalize, ngram_range=(1, 2), min_df=2, sublinear_tf=True)


def _words_chars():
    return FeatureUnion([("words", _words()),
                         ("chars", TfidfVectorizer(preprocessor=lexicon.normalize, analyzer="char_wb", ngram_range=(2, 5), min_df=3,
                                                   sublinear_tf=True, max_features=200000))])


def _lexicon_polarity(texts):
    return np.array([lexicon.analyze(3, t)["polarity"] for t in texts])


def _lexicon_predict(pol, lo, hi):
    return np.where(pol <= lo, "NEGATIVE", np.where(pol >= hi, "POSITIVE", "NEUTRAL"))


def macro(y, p):
    return float(f1_score(y, p, labels=LABELS, average="macro", zero_division=0))


class Candidate:
    """One algorithm: its features, the settings tried, and the one validation picked."""

    def __init__(self, name, features, make, grid):
        self.name, self.features, self.make, self.grid = name, features, make, grid
        self.model = self.setting = None
        self.val_f1 = 0.0
        self.train_seconds = 0.0

    def fit(self, x_train, y_train, x_val, y_val):
        t0 = time.time()
        xt = self.features.fit_transform(x_train)
        xv = self.features.transform(x_val)
        for setting in self.grid:
            m = self.make(setting).fit(xt, y_train)
            f = macro(y_val, m.predict(xv))
            if f > self.val_f1:
                self.val_f1, self.model, self.setting = f, m, setting
        self.train_seconds = time.time() - t0
        return self

    def predict(self, texts):
        return self.model.predict(self.features.transform(texts))


def candidates():
    return [
        Candidate("Naive Bayes", _words(), lambda a: MultinomialNB(alpha=a), [0.05, 0.1, 0.3, 1.0]),
        Candidate("Hồi quy logistic", _words_chars(), lambda c: LogisticRegression(C=c, max_iter=3000, class_weight="balanced"), [0.5, 1, 2, 4, 8]),
        Candidate("SVM tuyến tính", _words_chars(), lambda c: LinearSVC(C=c, class_weight="balanced"), [0.03, 0.1, 0.3, 1.0]),
    ]


# ---------- scores ----------

def scores(y, p) -> dict:
    prec, rec, f1, support = precision_recall_fscore_support(y, p, labels=LABELS, zero_division=0)
    return {"accuracy": round(float(accuracy_score(y, p)), 4), "macroF1": round(macro(y, p), 4),
            "perClass": {k: {"precision": round(float(prec[i]), 4), "recall": round(float(rec[i]), 4), "f1": round(float(f1[i]), 4),
                             "support": int(support[i])} for i, k in enumerate(LABELS)},
            "confusion": confusion_matrix(y, p, labels=LABELS).tolist()}


def bootstrap(y, preds: dict, best: str, rounds=1000) -> dict:
    """95% interval of each model's macro-F1, and of the best model's lead over each other model (paired)."""
    rng = np.random.default_rng(SEED)
    y = np.asarray(y)
    preds = {k: np.asarray(v) for k, v in preds.items()}
    samples = {k: [] for k in preds}
    for _ in range(rounds):
        idx = rng.integers(0, len(y), len(y))
        for k, p in preds.items():
            samples[k].append(macro(y[idx], p[idx]))
    out = {"rounds": rounds, "ci95": {}, "lead": {}}
    for k, s in samples.items():
        out["ci95"][k] = [round(float(np.percentile(s, 2.5)), 4), round(float(np.percentile(s, 97.5)), 4)]
        if k != best:
            d = np.array(samples[best]) - np.array(s)
            lo, hi = float(np.percentile(d, 2.5)), float(np.percentile(d, 97.5))
            out["lead"][k] = {"diff": round(float(d.mean()), 4), "ci95": [round(lo, 4), round(hi, 4)], "significant": lo > 0 or hi < 0}
    return out


def run(log=print) -> dict:
    data = load()
    tr_x, tr_y = [t for t, _ in data["train"]], [y for _, y in data["train"]]
    va_x, va_y = [t for t, _ in data["val"]], [y for _, y in data["val"]]
    te_x, te_y = [t for t, _ in data["test"]], [y for _, y in data["test"]]
    hand = review_data.test_set()
    hd_x, hd_y = [h["content"] for h in hand], [h["sentiment"] for h in hand]
    dist = lambda ys: {k: int(sum(1 for y in ys if y == k)) for k in LABELS}
    log(f"Dữ liệu: train {len(tr_x)} · kiểm định {len(va_x)} (Điện Máy Xanh) · test {len(te_x)} (Thế Giới Di Động; "
        f"bỏ {data['removedFromTest']} câu trùng nguyên văn với Điện Máy Xanh)")
    log(f"  Phân bố test: {dist(te_y)}")

    preds, hand_preds, systems = {}, {}, {}
    # the baselines
    preds["Luôn đoán Tích cực"] = ["POSITIVE"] * len(te_y)
    hand_preds["Luôn đoán Tích cực"] = ["POSITIVE"] * len(hd_y)
    systems["Luôn đoán Tích cực"] = {"setting": "-", "valF1": round(macro(va_y, ["POSITIVE"] * len(va_y)), 4), "trainSeconds": 0}
    pol_val = _lexicon_polarity(va_x)
    grid = [(lo, hi) for lo in np.arange(-1, 0.01, 0.125) for hi in np.arange(0, 1.01, 0.125) if lo < hi]
    lo, hi = max(grid, key=lambda g: macro(va_y, _lexicon_predict(pol_val, *g)))
    preds["Từ điển (luật)"] = list(_lexicon_predict(_lexicon_polarity(te_x), lo, hi))
    hand_preds["Từ điển (luật)"] = list(_lexicon_predict(_lexicon_polarity(hd_x), lo, hi))
    systems["Từ điển (luật)"] = {"setting": f"âm ≤ {lo:.3g}, dương ≥ {hi:.3g}", "valF1": round(macro(va_y, _lexicon_predict(pol_val, lo, hi)), 4), "trainSeconds": 0}

    fitted = {}
    for c in candidates():
        c.fit(tr_x, tr_y, va_x, va_y)
        t0 = time.time()
        preds[c.name] = list(c.predict(te_x))
        per_1000 = (time.time() - t0) / len(te_x) * 1000
        hand_preds[c.name] = list(c.predict(hd_x))
        systems[c.name] = {"setting": f"{'alpha' if c.name == 'Naive Bayes' else 'C'} = {c.setting}", "valF1": round(c.val_f1, 4),
                           "trainSeconds": round(c.train_seconds, 1), "msPer1000": round(per_1000 * 1000, 1)}
        fitted[c.name] = c
        log(f"  {c.name:18} chọn {systems[c.name]['setting']:12} F1 kiểm định {c.val_f1:.3f}  ({c.train_seconds:.0f}s)")

    best = max(fitted, key=lambda k: fitted[k].val_f1)   # picked on validation, like everything else
    for name in systems:
        systems[name]["test"] = scores(te_y, preds[name])
        systems[name]["handwritten"] = scores(hd_y, hand_preds[name])

    # the same algorithm, trained only on Shoppi's generated reviews: how far do they carry to real ones?
    base = review_data.base_set()
    gen = [c for c in candidates() if c.name == best][0]
    b_x, b_y = [b["content"] for b in base], [b["sentiment"] for b in base]
    bx_tr, bx_va, by_tr, by_va = train_test_split(b_x, b_y, test_size=0.15, stratify=b_y, random_state=SEED)
    gen.fit(bx_tr, by_tr, bx_va, by_va)
    generated = {"algorithm": best, "samples": len(base), "test": scores(te_y, list(gen.predict(te_x))),
                 "handwritten": scores(hd_y, list(gen.predict(hd_x)))}

    boot = bootstrap(te_y, preds, best)
    log(f"\nTest trên {len(te_y)} đánh giá Thế Giới Di Động (mô hình chưa từng thấy website này):")
    log(f"  {'Cách phân loại':22}{'Accuracy':>10}{'Macro-F1':>10}   KTC 95% macro-F1")
    for name, s in systems.items():
        ci = boot["ci95"][name]
        log(f"  {name:22}{s['test']['accuracy']:>10.1%}{s['test']['macroF1']:>10.3f}   [{ci[0]:.3f}; {ci[1]:.3f}]")
    log(f"\nTốt nhất trên tập kiểm định: {best}")
    for k in LABELS:
        v = systems[best]["test"]["perClass"][k]
        log(f"  {LABEL_VI[k]:10} precision {v['precision']:.3f}  recall {v['recall']:.3f}  F1 {v['f1']:.3f}  ({v['support']} câu)")
    log(f"Trên {len(hd_y)} đánh giá viết tay của Shoppi: {best} {systems[best]['handwritten']['accuracy']:.1%} · "
        f"từ điển {systems['Từ điển (luật)']['handwritten']['accuracy']:.1%} · "
        f"chỉ học dữ liệu sinh {generated['handwritten']['accuracy']:.1%}")
    log(f"Chỉ học {len(base)} đánh giá sinh của Shoppi, test Thế Giới Di Động: macro-F1 {generated['test']['macroF1']:.3f} "
        f"(học dữ liệu thật: {systems[best]['test']['macroF1']:.3f})")

    # a few mistakes of the best model, for the report's error analysis
    errors = [(t, y, p) for t, y, p in zip(te_x, te_y, preds[best]) if y != p]
    rng = np.random.default_rng(SEED)
    examples = [{"text": errors[i][0][:160], "gold": errors[i][1], "pred": errors[i][2]}
                for i in rng.choice(len(errors), min(8, len(errors)), replace=False)] if errors else []
    return {"dataset": DATASET, "license": "Apache-2.0", "raw": data["raw"], "removedFromTest": data["removedFromTest"],
            "sizes": {"train": len(tr_x), "val": len(va_x), "test": len(te_x), "handwritten": len(hd_y)},
            "distribution": {"train": dist(tr_y), "test": dist(te_y)}, "systems": systems, "best": best,
            "bootstrap": boot, "generatedOnly": generated, "errors": examples}
