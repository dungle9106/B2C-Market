"""Train Shoppi's AI models straight from the database, in Python, on every product of every category.

    python train_from_db.py              all three models
    python train_from_db.py reco         only the recommendation model (or: churn, fraud, reviews, sentiment, vision, nlu, specs; several allowed)

What it does, for each model:
  1. reads the history from PostgreSQL (orders, views, carts, likes, reviews, logins...)
  2. builds the training rows (the same features as the backend: ChurnService / FraudService / RecommendationService)
  3. trains with scikit-learn and evaluates on data the model never saw (the newest cases), against the old rules
  4. saves the model in models/ (the AI service uses it at once: the script calls its /reload)
  5. writes charts and a summary in reports/ (PNG + Markdown, ready for the project report)

The recommendation model is also scored per industry (top-level category: Điện tử, Thời trang, Mỹ phẩm...).
The review classifier (issues + sentiment) is tested on hand-written reviews against the keyword rules (lexicon).
Sentiment experiment (sentiment): Naive Bayes / logistic regression / linear SVM against the lexicon on 32 000 real
Vietnamese product reviews (public dataset, downloaded once into data/public/), with a confusion matrix (app/sentiment_bench.py).
Computer vision: the category of a product photo, MobileNetV2 features + logistic regression, against colour matching;
and image search (a product's other photos searched among every cover image), MobileNetV2 against colour matching.
Language (nlu, specs): understanding buyers' questions (category, specs, price, needs) and reading the specs of
product descriptions, against the backend's rules (app/nlu.py); also writes ai-finetune/data/*.jsonl for the LLM notebook.

Needs:    pip install -r requirements-train.txt (psycopg, matplotlib on top of the service libraries)
Database: PGHOST (127.0.0.1), PGPORT (5433), PGUSER (postgres), PGPASSWORD (123456), PGDATABASE (marketplace).
AI service to reload: AI_URL (http://localhost:8000).
"""
import json
import os
import sys
import time
import urllib.request
from collections import defaultdict
from datetime import datetime, timedelta

import matplotlib

matplotlib.use("Agg")  # files only, no window
import matplotlib.pyplot as plt
import numpy as np
import psycopg
from psycopg.rows import dict_row
from sklearn.metrics import f1_score, roc_curve
from sklearn.preprocessing import MultiLabelBinarizer

from app import lexicon, model as review_model, recommender, review_data, sentiment_bench, tabular

HERE = os.path.dirname(os.path.abspath(__file__))
REPORTS = os.path.join(HERE, "reports")
AI_URL = os.environ.get("AI_URL", "http://localhost:8000")
HORIZON = 60      # churn: "left" = no order in the next 60 days
CUTOFFS = 12      # churn: monthly cut-off dates replayed

# ==================== database ====================


def connect():
    return psycopg.connect(host=os.environ.get("PGHOST", "127.0.0.1"), port=int(os.environ.get("PGPORT", "5433")),
                           user=os.environ.get("PGUSER", "postgres"), password=os.environ.get("PGPASSWORD", "123456"),
                           dbname=os.environ.get("PGDATABASE", "marketplace"), row_factory=dict_row)


def rows(db, sql, params=None):
    with db.cursor() as cur:
        cur.execute(sql, params or {})
        return cur.fetchall()


def num(v):
    return 0.0 if v is None else float(v)


# ==================== 1. recommendation ====================

# every signal of interest, weighted: view 1, like 2, cart 3, purchase 5, good review +2, bad review -3
INTERACTIONS = """
    select user_id as u, product_id as i, 1.0 as w, extract(epoch from viewed_at) as ts from view_history
    union all select user_id, product_id, 3.0, extract(epoch from created_at) from product_events
        where type = 'ADD_TO_CART' and user_id is not null
    union all select user_id, product_id, 2.0, extract(epoch from created_at) from product_likes
    union all select o.buyer_id, oi.product_id, 5.0, extract(epoch from o.created_at)
        from order_items oi join orders o on o.id = oi.order_id where o.status <> 'CANCELLED'
    union all select buyer_id, product_id, case when rating >= 4 then 2.0 when rating <= 2 then -3.0 else 0 end,
        extract(epoch from created_at) from reviews
"""


def train_reco(db):
    print("\n=== 1. MÔ HÌNH GỢI Ý SẢN PHẨM (collaborative filtering) ===")
    interactions = [{"user": str(r["u"]), "item": int(r["i"]), "weight": float(r["w"]), "ts": num(r["ts"])}
                    for r in rows(db, f"select u, i, w, ts from ({INTERACTIONS}) x where w <> 0")]
    items = rows(db, """
        select p.id, p.name, p.category_id as category, coalesce(c.parent_id, c.id) as parent, coalesce(pc.name, c.name, 'Khác') as industry
        from products p left join categories c on c.id = p.category_id left join categories pc on pc.id = c.parent_id
        where p.active""")
    industry = {int(i["id"]): i["industry"] for i in items}
    per_industry = defaultdict(int)
    for i in items:
        per_industry[i["industry"]] += 1
    print(f"Dữ liệu: {len(interactions)} lượt tương tác, {len({r['user'] for r in interactions})} người mua, "
          f"{len(items)} sản phẩm thuộc {len(per_industry)} ngành hàng")

    t0 = time.time()
    info = recommender.train(interactions, [{"id": i["id"], "category": i["category"], "parent": i["parent"]} for i in items])
    print(f"Huấn luyện xong trong {time.time() - t0:.1f}s, tham số chọn trên tập validation: {info['params']}")
    m = info["metrics"]
    if not m:
        print("Chưa đủ người mua có từ 3 sản phẩm để đánh giá.")
        return {"info": info}
    print(f"\nĐánh giá trên {m['testUsers']} người mua (giấu sản phẩm cuối cùng của mỗi người):")
    table = [("Bán chạy nhất (luật cũ)", m["popular"]), ("Cùng danh mục (luật cũ)", m["sameCategory"]), ("MÔ HÌNH", m["model"])]
    print(f"  {'Cách gợi ý':26}{'HitRate@10':>11}{'NDCG@10':>9}{'Độ phủ':>8}")
    for name, v in table:
        print(f"  {name:26}{v['hitRate']:>11.3f}{v['ndcg']:>9.3f}{v['coverage']:>8.1%}")

    # the same test, split by the industry of the hidden product
    by = by_industry(interactions, items, info["params"], industry)
    print("\nTheo ngành hàng (ngành của sản phẩm bị giấu):")
    print(f"  {'Ngành hàng':30}{'Người':>6}{'Mô hình':>9}{'Luật':>7}")
    for name, v in sorted(by.items(), key=lambda kv: -kv[1]["n"]):
        print(f"  {name[:30]:30}{v['n']:>6}{v['model']:>9.3f}{v['rule']:>7.3f}")

    chart_reco(table, by, per_industry)

    # for the report: Precision/Recall@10 with several hidden products, cold start, matrix factorisation (SVD)
    bench = recommender.benchmark(interactions, [{"id": i["id"], "category": i["category"], "parent": i["parent"]} for i in items], info["params"])
    if bench:
        names = (("popular", "Bán chạy nhất"), ("sameCategory", "Cùng danh mục"), ("svd", f"SVD ({bench['svdFactors']} chiều)"), ("model", "MÔ HÌNH"))
        print(f"\nPhân rã ma trận SVD (số chiều chọn trên validation: {bench['svdFactors']}): "
              f"HitRate@10 {bench['svd']['hitRate']:.3f}, NDCG@10 {bench['svd']['ndcg']:.3f}")
        mn = bench.get("many")
        if mn:
            print(f"\nGiấu 30% sản phẩm cuối của {mn['users']} người mua (trung bình {mn['avgHeldOut']} sản phẩm/người):")
            print(f"  {'Cách gợi ý':26}{'Precision@10':>13}{'Recall@10':>10}{'NDCG@10':>9}{'HitRate@10':>11}")
            for k, name in names:
                v = mn[k]
                print(f"  {name:26}{v['precision']:>13.3f}{v['recall']:>10.3f}{v['ndcg']:>9.3f}{v['hitRate']:>11.3f}")
        print("\nNgười mua mới (chỉ giữ n sản phẩm gần nhất trong lịch sử), NDCG@10:")
        print(f"  {'n':>3}{'Người':>7}" + "".join(f"{name:>22}" for _, name in names))
        for c in bench["coldStart"]:
            print(f"  {c['history']:>3}{c['users']:>7}" + "".join(f"{c[k]['ndcg']:>22.3f}" for k, _ in names))
        chart_reco_eval(bench)
    return {"info": info, "byIndustry": by, "products": dict(per_industry), "bench": bench}


def by_industry(interactions, items, params, industry):
    """Re-runs recommender's test step and groups each hit (NDCG@10) by the industry of the hidden product."""
    pairs, sequences = recommender._aggregate(interactions)
    _, _, test = recommender._split(sequences)
    before = {u: s[:-1] if u in test else s for u, s in sequences.items()}
    tr = recommender._restrict(pairs, before)
    scorer = recommender._Scorer([{"id": i["id"], "category": i["category"], "parent": i["parent"]} for i in items], tr, list(before))
    model, _, same_category = recommender._rankers(scorer, tr, before)
    rank_model = model(params["beta"], params["gamma"])
    out = defaultdict(lambda: {"n": 0, "model": 0.0, "rule": 0.0})

    def gain(ranked, target):
        ranked = ranked[:recommender.K]
        return 1 / np.log2(ranked.index(target) + 2) if target in ranked else 0.0

    for u, target in test.items():
        g = out[industry.get(target, "Khác")]
        g["n"] += 1
        g["model"] += gain(rank_model(u), target)
        g["rule"] += gain(same_category(u), target)
    for g in out.values():
        g["model"] = round(g["model"] / g["n"], 4)
        g["rule"] = round(g["rule"] / g["n"], 4)
    return dict(out)


def chart_reco(table, by, per_industry):
    fig, ax = plt.subplots(1, 2, figsize=(14, 5.5), gridspec_kw={"width_ratios": [1, 2]})
    names = [t[0] for t in table]
    ax[0].bar(range(3), [t[1]["ndcg"] for t in table], color=["#bbbbbb", "#bbbbbb", "#ee4d2d"])
    ax[0].set_xticks(range(3), [n.replace(" (luật cũ)", "\n(luật cũ)") for n in names], fontsize=9)
    ax[0].set_title("NDCG@10 trên tập test")
    for k, t in enumerate(table):
        ax[0].text(k, t[1]["ndcg"], f"{t[1]['ndcg']:.3f}", ha="center", va="bottom")
    inds = sorted(by, key=lambda k: -by[k]["n"])
    x = np.arange(len(inds))
    ax[1].bar(x - 0.2, [by[k]["rule"] for k in inds], 0.4, label="Luật: cùng danh mục", color="#bbbbbb")
    ax[1].bar(x + 0.2, [by[k]["model"] for k in inds], 0.4, label="Mô hình", color="#ee4d2d")
    ax[1].set_xticks(x, [f"{k}\n({by[k]['n']} người)" for k in inds], rotation=35, ha="right", fontsize=8)
    ax[1].set_title("NDCG@10 theo ngành hàng")
    ax[1].legend()
    fig.suptitle(f"Mô hình gợi ý: {sum(per_industry.values())} sản phẩm, {len(per_industry)} ngành hàng")
    save(fig, "reco.png")


def chart_reco_eval(bench):
    keys = (("popular", "Bán chạy nhất", "#bbbbbb"), ("sameCategory", "Cùng danh mục", "#8c8c8c"),
            ("svd", f"SVD ({bench['svdFactors']} chiều)", "#9ec5fe"), ("model", "Mô hình", "#ee4d2d"))
    fig, ax = plt.subplots(1, 2, figsize=(14, 5))
    mn = bench.get("many")
    if mn:
        metrics = (("precision", "Precision@10"), ("recall", "Recall@10"), ("ndcg", "NDCG@10"), ("hitRate", "HitRate@10"))
        x = np.arange(len(metrics))
        for k, (key, name, color) in enumerate(keys):
            ax[0].bar(x + (k - 1.5) * 0.2, [mn[key][m] for m, _ in metrics], 0.2, label=name, color=color)
        ax[0].set_xticks(x, [n for _, n in metrics])
        ax[0].legend(fontsize=8)
        ax[0].set_title(f"Giấu 30% sản phẩm cuối của {mn['users']} người mua")
    cold = bench["coldStart"]
    xs = [c["history"] for c in cold]
    for key, name, color in keys:
        ax[1].plot(xs, [c[key]["ndcg"] for c in cold], marker="o", label=name, color=color, linewidth=2.5 if key == "model" else 1.5)
    ax[1].set_xticks(xs, [f"{n}\n({c['users']} người)" for n, c in zip(xs, cold)], fontsize=8)
    ax[1].set_xlabel("Số sản phẩm biết về người mua")
    ax[1].set_ylabel("NDCG@10")
    ax[1].legend(fontsize=8)
    ax[1].set_title("Khởi đầu lạnh: người mua mới")
    fig.suptitle("Mô hình gợi ý: đánh giá bổ sung")
    save(fig, "reco_eval.png")


# ==================== 2. churn ====================

CHURN_FEATURES = """
    with b as (
      select o.buyer_id as u, max(o.created_at) as last_at, min(o.created_at) as first_at, count(*) as n,
        count(*) filter (where o.created_at >= %(t)s - interval '90 days') as n90, sum(o.total) as spend
      from orders o where o.created_at < %(t)s and o.status <> 'CANCELLED' group by o.buyer_id
    )
    select b.u, b.spend, b.n, b.n90,
      extract(epoch from (%(t)s - b.last_at)) / 86400 as recency,
      case when b.n > 1 then extract(epoch from (b.last_at - b.first_at)) / 86400 / (b.n - 1) end as gap,
      (select count(*) from orders o where o.buyer_id = b.u and o.created_at < %(t)s and o.status = 'CANCELLED') as cancelled,
      (select count(*) from view_history v where v.user_id = b.u and v.viewed_at >= %(t)s - interval '30 days' and v.viewed_at < %(t)s) as views,
      (select count(*) from product_events e where e.user_id = b.u and e.type = 'ADD_TO_CART'
          and e.created_at >= %(t)s - interval '30 days' and e.created_at < %(t)s) as carts,
      (select count(*) from product_likes l where l.user_id = b.u and l.created_at >= %(t)s - interval '30 days' and l.created_at < %(t)s) as likes,
      (select count(*) from login_events l where l.user_id = b.u and l.result = 'SUCCESS'
          and l.created_at >= %(t)s - interval '30 days' and l.created_at < %(t)s) as logins,
      (select count(*) from return_requests r join orders o on o.id = r.order_id where o.buyer_id = b.u and r.created_at < %(t)s) as returns,
      (select count(*) from reviews r where r.buyer_id = b.u and r.rating <= 2 and r.created_at < %(t)s) as bad,
      (select avg(r.rating) from reviews r where r.buyer_id = b.u and r.created_at < %(t)s) as rating,
      extract(epoch from (%(t)s - u.created_at)) / 86400 as tenure
    from b join users u on u.id = b.u
    where u.role = 'BUYER' and u.deleted_at is null
"""


def churn_features(r):
    orders, cancelled = num(r["n"]), num(r["cancelled"])
    usual = HORIZON if r["gap"] is None else max(1.0, float(r["gap"]))
    recency = max(0.0, num(r["recency"]))
    return {"recencyDays": recency, "recencyRatio": recency / usual, "ordersTotal": orders, "orders90d": num(r["n90"]),
            "spendTotal": num(r["spend"]) / 1000, "avgGapDays": usual, "views30d": num(r["views"]), "carts30d": num(r["carts"]),
            "likes30d": num(r["likes"]), "logins30d": num(r["logins"]), "cancelRatio": cancelled / (orders + cancelled),
            "returns": num(r["returns"]), "badReviews": num(r["bad"]), "avgRating": num(r["rating"]), "tenureDays": max(0.0, num(r["tenure"]))}


def train_churn(db):
    print("\n=== 2. MÔ HÌNH DỰ ĐOÁN RỜI BỎ ===")
    latest = datetime.now() - timedelta(days=HORIZON)
    data = []
    for k in range(CUTOFFS):
        t = latest - timedelta(days=30 * k)
        came = {r["buyer_id"] for r in rows(db, """select distinct buyer_id from orders where status <> 'CANCELLED'
            and created_at >= %(t)s and created_at < %(t)s + interval '60 days'""", {"t": t})}
        found = rows(db, CHURN_FEATURES, {"t": t})
        for r in found:
            f = churn_features(r)
            data.append({"features": f, "label": 0 if r["u"] in came else 1, "rule": f["recencyDays"], "ts": t.timestamp()})
        if found:
            print(f"  mốc {t:%d/%m/%Y}: {len(found)} người mua, {sum(1 for r in found if r['u'] not in came)} không quay lại trong {HORIZON} ngày")
    return train_tabular(tabular.churn, data, "churn", "Dự đoán rời bỏ", "người mua × mốc thời gian", "Luật: số ngày chưa mua")


# ==================== 3. fraud ====================

FRAUD_FEATURES = """
    select o.id, o.created_at,
      o.total / 1000.0 as amount,
      (select count(*) from orders p where p.buyer_id = o.buyer_id and p.created_at < o.created_at) as prior_orders,
      coalesce(o.total / nullif((select percentile_cont(0.5) within group (order by p.total) from orders p
          where p.buyer_id = o.buyer_id and p.created_at < o.created_at and p.status <> 'CANCELLED'), 0), 1) as amount_ratio,
      extract(epoch from (o.created_at - u.created_at)) / 86400 as account_age,
      (select count(*) from orders p where p.buyer_id = o.buyer_id
          and p.created_at between o.created_at - interval '1 hour' and o.created_at) as orders_hour,
      (select count(*) from orders p where p.buyer_id = o.buyer_id
          and p.created_at between o.created_at - interval '24 hours' and o.created_at) as orders_day,
      case when pay.method = 'COD' then 1 else 0 end as cod,
      coalesce((select avg(case when p.status = 'CANCELLED' and p.shipped_at is not null
              or exists (select 1 from tracking_events t where t.order_id = p.id and t.stage = 'DELIVERY_FAILED') then 1.0 else 0 end)
          from orders p where p.buyer_id = o.buyer_id and p.created_at < o.created_at), 0) as prior_fail,
      (select count(distinct p.recipient_phone) from orders p where p.buyer_id = o.buyer_id
          and p.created_at between o.created_at - interval '7 days' and o.created_at) as phones_week,
      (select count(distinct p.buyer_id) from orders p where o.recipient_phone is not null
          and p.recipient_phone = o.recipient_phone and p.buyer_id <> o.buyer_id and p.created_at <= o.created_at) as phone_shared,
      (coalesce(o.discount, 0) + coalesce(o.combo_discount, 0) + coalesce(o.coin_discount, 0)) / nullif(o.subtotal, 0) as discount_ratio,
      (select coalesce(sum(i.quantity), 0) from order_items i where i.order_id = o.id) as quantity,
      case when exists (select 1 from login_events l where l.user_id = o.buyer_id and l.new_device and l.result = 'SUCCESS'
          and l.created_at between o.created_at - interval '24 hours' and o.created_at) then 1 else 0 end as new_device,
      (select count(*) from login_events l where l.user_id = o.buyer_id and l.result in ('BAD_PASSWORD', 'TWO_FACTOR_FAILED')
          and l.created_at between o.created_at - interval '24 hours' and o.created_at) as failed_logins,
      case when extract(hour from o.created_at) < 5 then 1 else 0 end as night,
      case when r.verdict = 'FRAUD' then 1 when r.verdict = 'SAFE' then 0
           when exists (select 1 from tracking_events t where t.order_id = o.id and t.stage = 'DELIVERY_FAILED')
                or (o.status = 'CANCELLED' and o.shipped_at is not null) then 1
           when o.status in ('DELIVERED', 'RETURN_REQUESTED', 'REFUNDED') then 0 end as label
    from orders o join users u on u.id = o.buyer_id left join payments pay on pay.order_id = o.id
      left join order_risks r on r.order_id = o.id
    order by o.created_at desc limit 200000
"""


def fraud_rule(f):
    """The backend's FraudRules.evaluate (same points), the baseline."""
    s = 0
    s += 25 if f["accountAgeDays"] < 1 else 10 if f["accountAgeDays"] < 7 else 0
    s += 20 if f["ordersLastHour"] >= 3 else 0
    s += 20 if f["priorOrders"] > 0 and f["amountRatio"] >= 5 else 0
    s += 10 if f["cod"] >= 1 and f["amount"] >= 5000 else 0
    s += 20 if f["phoneSharedAccounts"] >= 3 else 10 if f["phoneSharedAccounts"] >= 2 else 0
    s += 25 if f["priorOrders"] >= 2 and f["priorFailRatio"] >= 0.5 else 0
    s += 10 if f["discountRatio"] >= 0.5 else 0
    s += 25 if f["newDeviceLogin"] >= 1 and f["failedLogins24h"] >= 3 else 0
    s += 10 if f["quantity"] >= 20 else 0
    return min(100, s)


def train_fraud(db):
    print("\n=== 3. MÔ HÌNH PHÁT HIỆN GIAN LẬN ĐƠN ===")
    data = []
    for r in rows(db, FRAUD_FEATURES):
        f = {"amount": num(r["amount"]), "amountRatio": num(r["amount_ratio"]), "accountAgeDays": max(0.0, num(r["account_age"])),
             "priorOrders": num(r["prior_orders"]), "ordersLastHour": num(r["orders_hour"]), "ordersLastDay": num(r["orders_day"]),
             "cod": num(r["cod"]), "priorFailRatio": num(r["prior_fail"]), "phonesLast7d": num(r["phones_week"]),
             "phoneSharedAccounts": num(r["phone_shared"]), "discountRatio": num(r["discount_ratio"]), "quantity": num(r["quantity"]),
             "newDeviceLogin": num(r["new_device"]), "failedLogins24h": num(r["failed_logins"]), "nightHour": num(r["night"])}
        data.append({"features": f, "label": r["label"], "rule": fraud_rule(f), "ts": r["created_at"].timestamp()})
    known = [d for d in data if d["label"] is not None]
    print(f"Dữ liệu: {len(data)} đơn, {len(known)} đã biết kết quả ({sum(d['label'] for d in known)} bom hàng / gian lận)")
    return train_tabular(tabular.fraud, data, "fraud", "Phát hiện gian lận đơn", "đơn", "Luật thủ công")


# ==================== shared: churn & fraud ====================

def train_tabular(model, data, key, title, unit, rule_name):
    t0 = time.time()
    try:
        info = model.train(data)
    except ValueError as e:
        print(f"Chưa huấn luyện được: {e}")
        return {"error": str(e)}
    print(f"Huấn luyện xong trong {time.time() - t0:.1f}s: {info['algorithm']}, {info['labelled']} trường hợp có nhãn ({info['positives']} có)")
    m = info["metrics"]
    if not m:
        print("Quá ít trường hợp để chia tập theo thời gian: chưa có số đánh giá.")
        return {"info": info}
    print(f"\nĐánh giá trên {info['testCases']} {unit} mới nhất (mô hình chưa từng thấy). Validation chọn: {m['validation']}")
    print(f"  {'Cách chấm':24}{'ROC-AUC':>9}{'PR-AUC':>9}{'Prec@10%':>10}{'Recall@10%':>12}")
    names = {"rule": rule_name, "anomaly": "Chỉ Isolation Forest", "logistic": "Hồi quy logistic", "model": "MÔ HÌNH ĐƯỢC CHỌN"}
    for k in ("rule", "anomaly", "logistic", "model"):
        if k in m:
            v = m[k]
            print(f"  {names[k]:24}{v['rocAuc']:>9.3f}{v['prAuc']:>9.3f}{v['precisionTop']:>10.1%}{v['recallTop']:>12.1%}")
    if "compare" in m:
        c = m["compare"]
        print(f"  Mô hình - luật: ROC-AUC {c['aucDiff']:+.3f}, khoảng tin cậy 95% [{c['ci95'][0]:+.3f}, {c['ci95'][1]:+.3f}] "
              f"({'khác biệt có ý nghĩa' if c['significant'] else 'chưa đủ để kết luận khác biệt'}; mô hình thắng {c['modelBetter']:.0%} lần bootstrap)")
    print("Đặc trưng quan trọng nhất (trọng số hồi quy logistic, + là tăng rủi ro):")
    for f in info["importance"][:6]:
        print(f"  {LABELS.get(f['feature'], f['feature']):28}{f['weight']:+.3f}")
    chart_tabular(model.last_test, info, key, title, rule_name)
    return {"info": info}


def chart_tabular(test, info, key, title, rule_name):
    fig, ax = plt.subplots(1, 2, figsize=(13, 5))
    if test is not None and 0 < test["y"].sum() < len(test["y"]):
        for scores, name, color in ((test["rule"], rule_name, "#999999"), (test["model"], "Mô hình", "#ee4d2d")):
            fpr, tpr, _ = roc_curve(test["y"], scores)
            auc = info["metrics"]["model" if name == "Mô hình" else "rule"]["rocAuc"]
            ax[0].plot(fpr, tpr, color=color, lw=2, label=f"{name} (AUC = {auc:.3f})")
        ax[0].plot([0, 1], [0, 1], "--", color="#dddddd")
        ax[0].set_xlabel("Tỉ lệ báo nhầm")
        ax[0].set_ylabel("Tỉ lệ phát hiện đúng")
        ax[0].set_title(f"Đường ROC trên {len(test['y'])} trường hợp test")
        ax[0].legend(loc="lower right")
    imp = info["importance"][:8][::-1]
    ax[1].barh([LABELS.get(f["feature"], f["feature"]) for f in imp], [f["weight"] for f in imp], color=["#ee4d2d" if f["weight"] > 0 else "#26aa99" for f in imp])
    ax[1].axvline(0, color="#999999", lw=0.8)
    ax[1].set_title("Đặc trưng quan trọng (đỏ: tăng rủi ro, xanh: giảm)")
    fig.suptitle(f"{title}: {info['algorithm']}")
    save(fig, f"{key}.png")


# ==================== 4. review classifier ====================

def train_reviews(db):
    print("\n=== 4. BỘ PHÂN LOẠI ĐÁNH GIÁ (vấn đề + cảm xúc) ===")
    # what sellers corrected in the review hub, and what the LLM labelled
    own = [{"content": r["content"], "rating": int(r["rating"] or 3),
            "issues": [k for k in (r["issues"] or "").split(",") if k],
            **({"sentiment": r["sentiment"]} if r["sentiment"] in ("POSITIVE", "NEUTRAL", "NEGATIVE") else {})}
           for r in rows(db, """select content, rating, issues, sentiment from review_hub_items
                                where (issues_manual or analyzed_by = 'AI') and coalesce(trim(content), '') <> ''""")]
    base = review_data.base_set()
    print(f"Dữ liệu: {len(base)} đánh giá nền có nhãn + {len(own)} đánh giá người bán / AI đã gán nhãn trên sàn")
    t0 = time.time()
    info = review_model.train(own)
    print(f"Huấn luyện xong trong {time.time() - t0:.1f}s trên {info['samples']} đánh giá, {len(info['labels'])} loại vấn đề")

    test = review_data.test_set()
    from app import main  # the service's /analyze: model + keyword rules together, as used on the platform
    learned = review_model.predict(test)
    combined = main.analyze(main.AnalyzeRequest(items=[main.Review(id=k, rating=t["rating"], content=t["content"]) for k, t in enumerate(test)]))["results"]
    systems = {
        "Từ điển (luật cũ)": [lexicon.analyze(t["rating"], t["content"]) for t in test],
        "Mô hình": [{"issues": m["issues"], "sentiment": m["sentiment"] or review_model.sentiment_of(t["rating"])} for m, t in zip(learned, test)],
        "Mô hình + từ điển (đang dùng)": combined,
    }
    keys = list(lexicon.ISSUES)
    mlb = MultiLabelBinarizer(classes=keys).fit([keys])
    gold = mlb.transform([t["issues"] for t in test])
    print(f"\nĐánh giá trên {len(test)} đánh giá viết tay (câu chữ khác hẳn dữ liệu huấn luyện):")
    print(f"  {'Cách phân loại':32}{'F1 vấn đề':>10}{'Đúng hết':>10}{'Cảm xúc':>9}")
    scores = {}
    for name, out in systems.items():
        pred = mlb.transform([[i for i in o["issues"] if i in keys] for o in out])
        scores[name] = {
            "f1": round(float(f1_score(gold, pred, average="micro", zero_division=0)), 3),
            "exact": round(float(np.mean([set(o["issues"]) == set(t["issues"]) for o, t in zip(out, test)])), 3),
            "sentiment": round(float(np.mean([o["sentiment"] == t["sentiment"] for o, t in zip(out, test)])), 3),
            "perIssue": {k: round(float(f1_score(gold[:, j], pred[:, j], zero_division=0)), 3) for j, k in enumerate(keys) if gold[:, j].any()},
        }
        v = scores[name]
        print(f"  {name:32}{v['f1']:>10.3f}{v['exact']:>10.1%}{v['sentiment']:>9.1%}")
    best = "Mô hình + từ điển (đang dùng)"
    print("\nF1 theo từng loại vấn đề (từ điển → đang dùng):")
    for k, f in scores[best]["perIssue"].items():
        print(f"  {lexicon.ISSUES[k]:30}{scores['Từ điển (luật cũ)']['perIssue'][k]:>6.2f} → {f:.2f}")
    misses = [(t, o) for t, o in zip(test, combined) if set(o["issues"]) != set(t["issues"])]
    if misses:
        print(f"\nVí dụ phân loại chưa đúng ({len(misses)} câu):")
        for t, o in misses[:6]:
            print(f"  \"{t['content'][:70]}\"  đúng: {t['issues'] or '-'}  máy: {o['issues'] or '-'}")
    chart_reviews(scores)
    return {"info": info, "scores": scores, "test": len(test)}


def chart_reviews(scores):
    fig, ax = plt.subplots(1, 2, figsize=(14, 5), gridspec_kw={"width_ratios": [1, 1.6]})
    names = list(scores)
    colors = ["#bbbbbb", "#f5a38f", "#ee4d2d"]
    x = np.arange(3)
    for k, name in enumerate(names):
        vals = [scores[name]["f1"], scores[name]["exact"], scores[name]["sentiment"]]
        ax[0].bar(x + (k - 1) * 0.27, vals, 0.27, label=name, color=colors[k])
    ax[0].set_xticks(x, ["F1 vấn đề", "Đúng hết vấn đề", "Đúng cảm xúc"])
    ax[0].set_ylim(0, 1.05)
    ax[0].legend(fontsize=8, loc="lower right")
    ax[0].set_title("Trên đánh giá viết tay")
    issues = list(scores[names[-1]]["perIssue"])
    y = np.arange(len(issues))
    ax[1].barh(y + 0.2, [scores[names[0]]["perIssue"][i] for i in issues], 0.4, label=names[0], color="#bbbbbb")
    ax[1].barh(y - 0.2, [scores[names[-1]]["perIssue"][i] for i in issues], 0.4, label=names[-1], color="#ee4d2d")
    ax[1].set_yticks(y, [lexicon.ISSUES[i] for i in issues], fontsize=9)
    ax[1].set_xlim(0, 1.05)
    ax[1].invert_yaxis()
    ax[1].legend(fontsize=8)
    ax[1].set_title("F1 theo loại vấn đề")
    fig.suptitle("Bộ phân loại đánh giá: TF-IDF + hồi quy logistic")
    save(fig, "reviews.png")


# ==================== 4b. sentiment experiment (public reviews) ====================

def train_sentiment(db):
    print("\n=== 4b. THỰC NGHIỆM PHÂN LOẠI CẢM XÚC (đánh giá thật, dữ liệu công khai) ===")
    r = sentiment_bench.run()
    chart_sentiment(r)
    return r


def chart_sentiment(r):
    labels = sentiment_bench.LABELS
    vi = [sentiment_bench.LABEL_VI[k] for k in labels]
    names = list(r["systems"])
    best = r["best"]
    fig, ax = plt.subplots(1, 3, figsize=(17, 5), gridspec_kw={"width_ratios": [1.5, 1.1, 1]})
    x = np.arange(len(names))
    acc = [r["systems"][n]["test"]["accuracy"] for n in names]
    f1 = [r["systems"][n]["test"]["macroF1"] for n in names]
    ci = np.array([r["bootstrap"]["ci95"][n] for n in names])
    err = np.array([np.array(f1) - ci[:, 0], ci[:, 1] - np.array(f1)])
    ax[0].bar(x - 0.2, acc, 0.4, label="Accuracy", color="#f5a38f")
    ax[0].bar(x + 0.2, f1, 0.4, yerr=err, capsize=3, label="Macro-F1 (KTC 95%)", color="#ee4d2d")
    for i, n in enumerate(names):
        ax[0].text(i + 0.2, f1[i] + err[1][i] + 0.015, f"{f1[i]:.2f}", ha="center", fontsize=8)
    ax[0].set_xticks(x, [n + (" ★" if n == best else "") for n in names], fontsize=8, rotation=12)
    ax[0].set_ylim(0, 1)
    ax[0].legend(fontsize=8, loc="upper left")
    ax[0].set_title(f"Test: {r['sizes']['test']} đánh giá Thế Giới Di Động")
    cm = np.array(r["systems"][best]["test"]["confusion"], dtype=float)
    share = cm / cm.sum(axis=1, keepdims=True)
    ax[1].imshow(share, cmap="Oranges", vmin=0, vmax=1)
    for i in range(3):
        for j in range(3):
            ax[1].text(j, i, f"{int(cm[i, j])}\n{share[i, j]:.0%}", ha="center", va="center", fontsize=9,
                       color="white" if share[i, j] > 0.55 else "black")
    ax[1].set_xticks(range(3), vi)
    ax[1].set_yticks(range(3), vi)
    ax[1].set_xlabel("Máy đoán")
    ax[1].set_ylabel("Thực tế (theo số sao)")
    ax[1].set_title(f"Ma trận nhầm lẫn: {best}")
    shown = [n for n in names if n != "Luôn đoán Tích cực"]
    y = np.arange(3)
    w = 0.8 / len(shown)
    colors = ["#bbbbbb", "#9ec5fe", "#ee4d2d", "#f5a38f", "#7bd389"]
    for k, n in enumerate(shown):
        ax[2].barh(y + (k - (len(shown) - 1) / 2) * w, [r["systems"][n]["test"]["perClass"][c]["f1"] for c in labels], w, label=n, color=colors[k % len(colors)])
    ax[2].set_yticks(y, vi)
    ax[2].set_xlim(0, 1)
    ax[2].invert_yaxis()
    ax[2].legend(fontsize=7, loc="upper center", bbox_to_anchor=(0.5, -0.08), ncol=2)
    ax[2].set_title("F1 theo từng lớp")
    fig.suptitle("Phân loại cảm xúc đánh giá: học trên Điện Máy Xanh, test trên Thế Giới Di Động")
    save(fig, "sentiment.png")


# ==================== 5. computer vision ====================

UPLOADS = os.environ.get("UPLOAD_DIR", os.path.join(HERE, "..", "uploads"))


def train_vision(db):
    print("\n=== 5. THỊ GIÁC MÁY TÍNH: ĐOÁN DANH MỤC TỪ ẢNH SẢN PHẨM ===")
    from sklearn.model_selection import GroupKFold
    from app import vision
    found = rows(db, """
        select pi.url, p.id as product, p.name, p.category_id as category, c.name as category_name,
               coalesce(c.parent_id, c.id) as industry, coalesce(pc.name, c.name) as industry_name
        from product_images pi join products p on p.id = pi.product_id join categories c on c.id = p.category_id
        left join categories pc on pc.id = c.parent_id
        where p.active order by p.id, pi.position""")
    data, images = [], []
    for r in found:
        path = os.path.join(UPLOADS, os.path.basename(r["url"] or ""))
        if os.path.isfile(path):
            images.append(open(path, "rb").read())
            data.append(r)
    names = {r["category"]: r["category_name"] for r in data} | {r["industry"]: r["industry_name"] for r in data}
    print(f"Dữ liệu: {len(data)} ảnh của {len({r['product'] for r in data})} sản phẩm, "
          f"{len({r['category'] for r in data})} danh mục, {len({r['industry'] for r in data})} ngành hàng")
    t0 = time.time()
    emb = vision.embed(images)
    col = np.stack([vision.colour(b) for b in images])
    print(f"MobileNetV2 trích đặc trưng {len(images)} ảnh trong {time.time() - t0:.1f}s")
    groups = np.array([r["product"] for r in data])

    results = {}
    for task, title in (("industry", "Ngành hàng"), ("category", "Danh mục")):
        y = np.array([r[task] for r in data])
        # only classes with at least 2 products can be tested on a product the model never saw
        per_class = {}
        for label, g in zip(y, groups):
            per_class.setdefault(label, set()).add(g)
        ok = np.array([len(per_class[label]) >= 2 for label in y])
        idx = np.nonzero(ok)[0]
        folds = GroupKFold(n_splits=5).split(idx, y[idx], groups[idx])
        hits = {m: [0, 0] for m in ("colour", "nearest", "model")}
        per_industry = {}
        for tr_i, te_i in folds:
            tr, te = idx[tr_i], idx[te_i]
            clf = vision.fit(emb[tr], y[tr])
            proba = clf.predict_proba(emb[te])
            for k, j in enumerate(te):
                ranked = {
                    "colour": nearest_labels(col[tr], y[tr], col[j]),
                    "nearest": nearest_labels(emb[tr], y[tr], emb[j]),
                    "model": [clf.classes_[c] for c in np.argsort(-proba[k])[:3]],
                }
                for m, labels in ranked.items():
                    hits[m][0] += labels[0] == y[j]
                    hits[m][1] += y[j] in labels[:3]
                if task == "industry":
                    s = per_industry.setdefault(names[y[j]], [0, 0])
                    s[0] += 1
                    s[1] += ranked["model"][0] == y[j]
        n = len(idx)
        results[task] = {m: {"top1": round(h[0] / n, 3), "top3": round(h[1] / n, 3)} for m, h in hits.items()}
        results[task]["tested"] = n
        results[task]["classes"] = len({label for label in y[idx]})
        if task == "industry":
            results["perIndustry"] = {k: round(v[1] / v[0], 3) for k, v in sorted(per_industry.items(), key=lambda kv: -kv[1][0])}
            results["perIndustryCount"] = {k: v[0] for k, v in per_industry.items()}
        print(f"\n{title}: test trên {n} ảnh của sản phẩm chưa từng thấy ({results[task]['classes']} lớp, chia 5 phần theo sản phẩm)")
        print(f"  {'Cách đoán':36}{'Đúng top-1':>11}{'Đúng top-3':>11}")
        for m, label in (("colour", "So màu ảnh giống nhất (cách cũ)"), ("nearest", "MobileNet, ảnh giống nhất"),
                         ("model", "MobileNet + hồi quy logistic")):
            print(f"  {label:36}{results[task][m]['top1']:>11.1%}{results[task][m]['top3']:>11.1%}")
    print("\nĐúng top-1 theo ngành hàng (mô hình):")
    for k, v in results["perIndustry"].items():
        print(f"  {k:30}{results['perIndustryCount'][k]:>4} ảnh  {v:.0%}")

    results["search"] = image_search_test(data, emb, col, groups)

    # the model the platform uses: every photo
    vision.save(vision.fit(emb, [r["category"] for r in data]), vision.fit(emb, [r["industry"] for r in data]),
                {"images": len(data), "products": len(set(groups)), "categories": len({r["category"] for r in data}),
                 "industries": len({r["industry"] for r in data}), "metrics": {k: results[k] for k in ("industry", "category")}})
    chart_vision(results)
    return results


def image_search_test(data, emb, col, groups):
    """Image search as the buyer uses it: the gallery is each product's cover (first photo), the queries its other
    photos. Is the right product first / in the top 5, and how many of the top 10 are of the same category?
    The category bonus uses a classifier that never saw the product (5 parts by product), like a new upload."""
    from sklearn.model_selection import GroupKFold
    from app import vision
    cat = np.array([r["category"] for r in data])
    first = {}
    for i, p in enumerate(groups):
        first.setdefault(p, i)
    g = np.array(sorted(first.values()))
    q = np.array([i for i in range(len(data)) if first[groups[i]] != i])
    if len(q) == 0:
        return None
    cat_p = {}
    for tr, te in GroupKFold(n_splits=5).split(emb, cat, groups):
        clf = vision.fit(emb[tr], cat[tr])
        for k, j in enumerate(te):
            cat_p[j] = dict(zip(clf.classes_, clf.predict_proba(emb[j:j + 1])[0]))

    def score(sims):
        top1 = top5 = same = 0
        for qi, s in zip(q, sims):
            order = g[np.argsort(-s)]
            top1 += groups[order[0]] == groups[qi]
            top5 += groups[qi] in groups[order[:5]]
            same += np.mean(cat[order[:10]] == cat[qi])
        n = len(q)
        return {"top1": round(top1 / n, 3), "top5": round(top5 / n, 3), "sameCategory10": round(same / n, 3)}

    out = {"queries": len(q), "gallery": len(g),
           "colour": score([col[g] @ col[qi] for qi in q]),
           "mobilenet": score([emb[g] @ emb[qi] for qi in q]),
           # what ImageSearchService does: cosine + 0.2 x probability of the product's category
           "boosted": score([emb[g] @ emb[qi] + 0.2 * np.array([cat_p[qi].get(cat[gi], 0) for gi in g]) for qi in q])}
    print(f"\nTìm kiếm bằng ảnh: {len(q)} ảnh phụ của sản phẩm, tìm trong {len(g)} ảnh bìa")
    print(f"  {'Cách tìm':36}{'Đúng SP top-1':>14}{'Đúng SP top-5':>14}{'Cùng danh mục/10':>18}")
    for m, label in (("colour", "So màu ảnh (cách cũ)"), ("mobilenet", "MobileNet, ảnh giống nhất"),
                     ("boosted", "MobileNet + ưu tiên danh mục")):
        r = out[m]
        print(f"  {label:36}{r['top1']:>14.1%}{r['top5']:>14.1%}{r['sameCategory10']:>18.1%}")
    return out


def nearest_labels(train_x, train_y, x, k=3):
    """Labels of the most similar training photos (cosine), without repeats: what an image search would answer."""
    order = np.argsort(-(train_x @ x))
    out = []
    for j in order:
        if train_y[j] not in out:
            out.append(train_y[j])
            if len(out) == k:
                break
    return out


def chart_vision(results):
    fig, ax = plt.subplots(1, 2, figsize=(14, 5), gridspec_kw={"width_ratios": [1, 1.3]})
    methods = [("colour", "So màu (cách cũ)", "#bbbbbb"), ("nearest", "MobileNet, ảnh giống nhất", "#f5a38f"), ("model", "MobileNet + logistic", "#ee4d2d")]
    x = np.arange(4)
    for k, (m, label, color) in enumerate(methods):
        vals = [results["industry"][m]["top1"], results["industry"][m]["top3"], results["category"][m]["top1"], results["category"][m]["top3"]]
        ax[0].bar(x + (k - 1) * 0.27, vals, 0.27, label=label, color=color)
    ax[0].set_xticks(x, ["Ngành hàng\ntop-1", "Ngành hàng\ntop-3", "Danh mục\ntop-1", "Danh mục\ntop-3"])
    ax[0].set_ylim(0, 1.05)
    ax[0].legend(fontsize=8, loc="upper right")
    ax[0].set_title("Tỉ lệ đoán đúng trên sản phẩm chưa từng thấy")
    per = results["perIndustry"]
    names = list(per)[::-1]
    ax[1].barh(names, [per[k] for k in names], color="#ee4d2d")
    ax[1].set_yticks(range(len(names)), [f"{k} ({results['perIndustryCount'][k]} ảnh)" for k in names], fontsize=8)
    ax[1].set_xlim(0, 1.05)
    ax[1].set_title("Đúng ngành hàng (top-1) theo từng ngành")
    fig.suptitle("Thị giác máy tính: đoán danh mục từ ảnh sản phẩm (MobileNetV2 + hồi quy logistic)")
    save(fig, "vision.png")


# ==================== 6. language: buyers' questions and product descriptions ====================

NLU_PRODUCTS = """
    select p.id, p.name, p.description, p.price, p.specs, c.id as category_id, c.name as category, pc.name as parent,
           p.specs->>'brand' as brand
    from products p join categories c on c.id = p.category_id left join categories pc on pc.id = c.parent_id
    where c.parent_id is not null
    order by p.id
"""
FINETUNE_DATA = os.path.join(HERE, "..", "ai-finetune", "data")
POLICY_NAMES = {"rules": "Luật", "model": "Mô hình", "rules+model": "Luật + mô hình bù chỗ trống", "model+rules": "Mô hình trước, luật bù"}


def nlu_products(db):
    out = []
    for r in rows(db, NLU_PRODUCTS):
        r["price"] = num(r["price"])
        out.append(r)
    return out


def train_nlu(db):
    from app import nlu, nlu_cases, nlu_data
    products = nlu_products(db)
    categories = {r["category"]: {"id": r["category_id"], "parent": r["parent"]} for r in products}
    data = nlu_data.queries(products)
    print(f"\n=== Hiểu câu hỏi: {len(data['train'])} câu huấn luyện, {len(categories)} danh mục + NONE ===")
    model, fit = nlu.train_queries(data, categories)
    hand = [{"text": t, "category": c, "slots": s, "prefs": p} for t, c, s, p in nlu_cases.QUERIES]
    index = [(set(normalize_name(r["name"]).split()) | set(normalize_name(r["category"]).split()), r["category"], 0) for r in products]
    report = nlu.evaluate_queries(model, {"test_seen": data["test_seen"], "test_unseen": data["test_unseen"], "handwritten": hand}, index)
    model["report"] = {k: {kk: vv for kk, vv in v.items() if kk != "misses"} for k, v in report.items()}
    nlu.save(nlu_model=model)
    for name, r in report.items():
        c = r["category"]
        print(f"[{name}] {r['n']} câu — danh mục: từ khóa {c['keyword']:.1%}, mô hình {c['model']:.1%} (top-3 {c['modelTop3']:.1%}), "
              f"kết hợp {c['combined']:.1%}; thông số/giá F1: luật {r['slots']['rules']['f1']:.3f}, mô hình {r['slots']['model']['f1']:.3f}, "
              f"{model['policy']} {r['slots'][model['policy']]['f1']:.3f}")
    print(f"→ chọn trên tập kiểm định: thông số/giá = {model['policy']}, ưu tiên = {model['prefs_policy']}, ngưỡng danh mục {model['threshold']}")
    for m in report["handwritten"]["misses"][:8]:
        print("   sai:", m["text"], "| đúng", m["gold"], "| luật", m["rules"], "| mô hình", m["model"])
    export_finetune("queries", data, hand, lambda r: r["text"], lambda r: {"category": r["category"], "slots": r["slots"], "prefs": r["prefs"]})
    chart_nlu(report, model)
    return {"fit": fit, "report": report, "policy": model["policy"], "prefsPolicy": model["prefs_policy"], "threshold": model["threshold"],
            "samples": len(data["train"]), "categories": len(categories)}


def normalize_name(t):
    from app.lexicon import normalize
    return normalize(t)


def train_specs(db):
    from app import nlu, nlu_cases, nlu_data
    products = nlu_products(db)
    data = nlu_data.descriptions(products)
    print(f"\n=== Trích thông số từ mô tả: {len(data['train'])} mô tả huấn luyện ===")
    model, fit = nlu.train_specs(data)
    hand = [{"name": n, "description": d, "specs": s} for n, d, s in nlu_cases.DESCRIPTIONS]
    report = nlu.evaluate_specs(model, {"test_seen": data["test_seen"], "test_unseen": data["test_unseen"], "handwritten": hand})
    model["report"] = {k: {kk: vv for kk, vv in v.items() if kk != "misses"} for k, v in report.items()}
    nlu.save(specs_model=model)
    for name, r in report.items():
        s = r["scores"]
        print(f"[{name}] {r['n']} mô tả — F1: luật {s['rules']['f1']:.3f}, mô hình {s['model']['f1']:.3f}, luật+mô hình {s['rules+model']['f1']:.3f}, "
              f"mô hình+luật {s['model+rules']['f1']:.3f}")
    print(f"→ chọn trên tập kiểm định: {model['policy']}")
    for m in report["handwritten"]["misses"][:8]:
        print("   sai:", m["name"], "| đúng", m["gold"], "| luật", m["rules"], "| mô hình", m["model"])
    export_finetune("specs", data, hand, lambda r: f"{r['name']}\n{r['description']}", lambda r: r["specs"])
    chart_specs(report, model)
    return {"fit": fit, "report": report, "policy": model["policy"], "samples": len(data["train"])}


def export_finetune(task, data, hand, inp, out):
    """The same splits as JSON lines for the LLM notebook (ai-finetune/notebooks/nlu_qwen_lora.ipynb)."""
    os.makedirs(FINETUNE_DATA, exist_ok=True)
    for split, items in list(data.items()) + [("handwritten", hand)]:
        with open(os.path.join(FINETUNE_DATA, f"{task}_{split}.jsonl"), "w", encoding="utf-8") as f:
            for r in items:
                f.write(json.dumps({"input": inp(r), "output": out(r)}, ensure_ascii=False) + "\n")
    print(f"→ dữ liệu cho notebook LLM: ai-finetune/data/{task}_*.jsonl")


SET_NAMES = {"test_seen": "Sản phẩm mới,\ncách viết đã học", "test_unseen": "Sản phẩm mới,\ncách viết chưa học", "handwritten": "Câu viết tay"}


def chart_nlu(report, model):
    sets = [k for k in SET_NAMES if k in report]
    fig, ax = plt.subplots(1, 2, figsize=(14, 5))
    x = np.arange(len(sets))
    for k, (key, label, color) in enumerate([("keyword", "Tìm từ khóa (cách hiện tại)", "#bbbbbb"), ("model", "Mô hình", "#f5a38f"),
                                              ("combined", "Mô hình khi chắc, còn lại từ khóa", "#ee4d2d")]):
        ax[0].bar(x + (k - 1) * 0.27, [report[s]["category"][key] for s in sets], 0.27, label=label, color=color)
    ax[0].set_xticks(x, [SET_NAMES[s] for s in sets], fontsize=8)
    ax[0].set_ylim(0, 1.35)
    ax[0].legend(fontsize=8, loc="upper center", ncol=2)
    ax[0].set_title("Đoán đúng danh mục được hỏi")
    pol = model["policy"]
    for k, (key, label, color) in enumerate([("rules", "Luật (hiện tại)", "#bbbbbb"), ("model", "Mô hình", "#f5a38f"),
                                              (pol, f"Đang dùng: {POLICY_NAMES[pol]}", "#ee4d2d")]):
        ax[1].bar(x + (k - 1) * 0.27, [report[s]["slots"][key]["f1"] for s in sets], 0.27, label=label, color=color)
    ax[1].set_xticks(x, [SET_NAMES[s] for s in sets], fontsize=8)
    ax[1].set_ylim(0, 1.35)
    ax[1].legend(fontsize=8, loc="upper center", ncol=2)
    ax[1].set_title("F1 đọc thông số và giá (RAM, bộ nhớ, pin, camera, màn hình, giá)")
    fig.suptitle("Hiểu câu hỏi của người mua: mô hình tự huấn luyện so với luật")
    save(fig, "nlu.png")


def chart_specs(report, model):
    sets = [k for k in SET_NAMES if k in report]
    fig, ax = plt.subplots(1, 2, figsize=(14, 5))
    x = np.arange(len(sets))
    pol = model["policy"]
    for k, (key, label, color) in enumerate([("rules", "Luật (hiện tại)", "#bbbbbb"), ("model", "Mô hình", "#f5a38f"),
                                              (pol, f"Đang dùng: {POLICY_NAMES[pol]}", "#ee4d2d")]):
        ax[0].bar(x + (k - 1) * 0.27, [report[s]["scores"][key]["f1"] for s in sets], 0.27, label=label, color=color)
    ax[0].set_xticks(x, [SET_NAMES[s] for s in sets], fontsize=8)
    ax[0].set_ylim(0, 1.35)
    ax[0].legend(fontsize=8, loc="upper center", ncol=2)
    ax[0].set_title("F1 trích thông số từ mô tả")
    per = report.get("handwritten", report[sets[-1]])["perKey"]
    keys = list(per)
    xx = np.arange(len(keys))
    ax[1].bar(xx - 0.2, [per[k]["rules"] for k in keys], 0.4, label="Luật", color="#bbbbbb")
    ax[1].bar(xx + 0.2, [per[k][pol] for k in keys], 0.4, label=POLICY_NAMES[pol], color="#ee4d2d")
    ax[1].set_xticks(xx, keys, fontsize=8, rotation=20)
    ax[1].set_ylim(0, 1.35)
    ax[1].legend(fontsize=8, loc="upper center", ncol=2)
    ax[1].set_title("Theo từng thông số (mô tả viết tay)")
    fig.suptitle("Đọc thông số kỹ thuật trong mô tả sản phẩm: mô hình tự huấn luyện so với luật")
    save(fig, "specs.png")


# the features in Vietnamese, for the console and the charts
LABELS = {
    "recencyDays": "Số ngày chưa mua", "recencyRatio": "Chưa mua / nhịp mua thường", "ordersTotal": "Tổng số đơn",
    "orders90d": "Số đơn 90 ngày", "spendTotal": "Tổng chi tiêu", "avgGapDays": "Nhịp mua (ngày/đơn)", "views30d": "Lượt xem 30 ngày",
    "carts30d": "Thêm giỏ 30 ngày", "likes30d": "Lượt thích 30 ngày", "logins30d": "Đăng nhập 30 ngày", "cancelRatio": "Tỉ lệ hủy đơn",
    "returns": "Số lần trả hàng", "badReviews": "Số đánh giá 1-2 sao", "avgRating": "Điểm đánh giá TB", "tenureDays": "Thâm niên (ngày)",
    "amount": "Giá trị đơn", "amountRatio": "Giá trị / thói quen", "accountAgeDays": "Tuổi tài khoản", "priorOrders": "Số đơn trước đó",
    "ordersLastHour": "Đơn trong 1 giờ", "ordersLastDay": "Đơn trong 24 giờ", "cod": "Thanh toán COD", "priorFailRatio": "Tỉ lệ bom hàng trước",
    "phonesLast7d": "Số SĐT trong 7 ngày", "phoneSharedAccounts": "SĐT dùng chung", "discountRatio": "Tỉ lệ giảm giá",
    "quantity": "Số lượng", "newDeviceLogin": "Thiết bị mới", "failedLogins24h": "Đăng nhập sai 24h", "nightHour": "Đặt lúc 0h-5h",
}


# ==================== output ====================

def save(fig, name):
    os.makedirs(REPORTS, exist_ok=True)
    fig.tight_layout()
    fig.savefig(os.path.join(REPORTS, name), dpi=130)
    plt.close(fig)
    print(f"→ biểu đồ: reports/{name}")


def write_summary(results):
    lines = [f"# Kết quả huấn luyện ({datetime.now():%d/%m/%Y %H:%M})", ""]
    r = results.get("reco", {})
    if r.get("info", {}).get("metrics"):
        m = r["info"]["metrics"]
        lines += ["## Gợi ý sản phẩm", "", f"{r['info']['users']} người mua, {r['info']['items']} sản phẩm, {len(r['products'])} ngành hàng. "
                  f"Test: {m['testUsers']} người mua.", "", "| Cách gợi ý | HitRate@10 | NDCG@10 | Độ phủ |", "|---|---|---|---|"]
        for name, k in (("Bán chạy nhất", "popular"), ("Cùng danh mục", "sameCategory"), ("**Mô hình**", "model")):
            lines.append(f"| {name} | {m[k]['hitRate']:.3f} | {m[k]['ndcg']:.3f} | {m[k]['coverage']:.1%} |")
        lines += ["", "| Ngành hàng | Người mua test | NDCG mô hình | NDCG luật |", "|---|---|---|---|"]
        for name, v in sorted(r["byIndustry"].items(), key=lambda kv: -kv[1]["n"]):
            lines.append(f"| {name} | {v['n']} | {v['model']:.3f} | {v['rule']:.3f} |")
        lines += ["", "![](reco.png)", ""]
        lines += summary_reco_bench(r.get("bench"), m)
    r = results.get("reviews", {})
    if r.get("scores"):
        lines += ["## Bộ phân loại đánh giá", "", f"Huấn luyện trên {r['info']['samples']} đánh giá ({r['info'].get('own') or 0} từ sàn). "
                  f"Test trên {r['test']} đánh giá viết tay.", "", "| Cách phân loại | F1 vấn đề | Đúng hết vấn đề | Đúng cảm xúc |", "|---|---|---|---|"]
        for name, v in r["scores"].items():
            lines.append(f"| {name} | {v['f1']:.3f} | {v['exact']:.1%} | {v['sentiment']:.1%} |")
        lines += ["", "![](reviews.png)", ""]
    lines += summary_sentiment(results.get("sentiment"))
    v = results.get("vision")
    if v:
        lines += ["## Thị giác máy tính: đoán danh mục từ ảnh", "", "Test theo sản phẩm (5 phần, ảnh của một sản phẩm không nằm ở cả hai phía).", "",
                  "| Cách đoán | Ngành top-1 | Ngành top-3 | Danh mục top-1 | Danh mục top-3 |", "|---|---|---|---|---|"]
        for m, label in (("colour", "So màu (cách cũ)"), ("nearest", "MobileNet, ảnh giống nhất"), ("model", "**MobileNet + hồi quy logistic**")):
            lines.append(f"| {label} | {v['industry'][m]['top1']:.1%} | {v['industry'][m]['top3']:.1%} | {v['category'][m]['top1']:.1%} | {v['category'][m]['top3']:.1%} |")
        lines += ["", "![](vision.png)", ""]
        s = v.get("search")
        if s:
            lines += ["### Tìm kiếm bằng ảnh", "", f"{s['queries']} ảnh phụ của sản phẩm, tìm trong {s['gallery']} ảnh bìa.", "",
                      "| Cách tìm | Đúng sản phẩm top-1 | Đúng sản phẩm top-5 | Cùng danh mục trong top-10 |", "|---|---|---|---|"]
            for m, label in (("colour", "So màu (cách cũ)"), ("mobilenet", "MobileNet"), ("boosted", "**MobileNet + ưu tiên danh mục**")):
                lines.append(f"| {label} | {s[m]['top1']:.1%} | {s[m]['top5']:.1%} | {s[m]['sameCategory10']:.1%} |")
            lines.append("")
    for key, title in (("churn", "Dự đoán rời bỏ"), ("fraud", "Phát hiện gian lận đơn")):
        info = results.get(key, {}).get("info")
        if info and info.get("metrics"):
            m = info["metrics"]
            lines += [f"## {title}", "", f"Thuật toán: {info['algorithm']}. {info['labelled']} trường hợp có nhãn ({info['positives']} có), "
                      f"test trên {info['testCases']} trường hợp mới nhất.", "", "| Cách chấm | ROC-AUC | PR-AUC | Precision top 10% | Recall top 10% |",
                      "|---|---|---|---|---|"]
            for k, name in (("rule", "Luật"), ("anomaly", "Isolation Forest"), ("logistic", "Hồi quy logistic"), ("model", "**Mô hình**")):
                if k in m:
                    lines.append(f"| {name} | {m[k]['rocAuc']:.3f} | {m[k]['prAuc']:.3f} | {m[k]['precisionTop']:.1%} | {m[k]['recallTop']:.1%} |")
            if "compare" in m:
                c = m["compare"]
                lines += ["", f"**Mô hình so với luật:** ROC-AUC chênh {c['aucDiff']:+.3f}, khoảng tin cậy 95% "
                              f"[{c['ci95'][0]:+.3f}; {c['ci95'][1]:+.3f}] (bootstrap ghép cặp {c['rounds']} lần trên tập test). "
                              + ("Khác biệt có ý nghĩa thống kê." if c["significant"] else
                                 "Khoảng chứa 0: **chưa đủ dữ liệu để nói mô hình hơn hay kém luật**.")]
            lines += ["", f"![]({key}.png)", ""]
    lines += summary_language(results)
    os.makedirs(REPORTS, exist_ok=True)
    with open(os.path.join(REPORTS, "summary.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(lines))
    print("\n→ tóm tắt: reports/summary.md")


def summary_reco_bench(b, m):
    if not b:
        return []
    names = (("popular", "Bán chạy nhất"), ("sameCategory", "Cùng danh mục"), ("svd", f"Phân rã ma trận SVD ({b['svdFactors']} chiều)"), ("model", "**Mô hình**"))
    lines = ["### Đánh giá bổ sung", "",
             f"**Phân rã ma trận (SVD)** làm mô hình so sánh, số chiều chọn trên tập kiểm định: HitRate@10 {b['svd']['hitRate']:.3f}, "
             f"NDCG@10 {b['svd']['ndcg']:.3f} (mô hình: {m['model']['hitRate']:.3f} / {m['model']['ndcg']:.3f}).", ""]
    mn = b.get("many")
    if mn:
        lines += [f"**Precision@10 / Recall@10:** giấu 30% sản phẩm cuối (ít nhất 2) của {mn['users']} người mua có từ 5 sản phẩm, "
                  f"trung bình {mn['avgHeldOut']} sản phẩm cần đoán mỗi người.", "",
                  "| Cách gợi ý | Precision@10 | Recall@10 | NDCG@10 | HitRate@10 | Độ phủ |", "|---|---|---|---|---|---|"]
        for k, name in names:
            v = mn[k]
            lines.append(f"| {name} | {v['precision']:.3f} | {v['recall']:.3f} | {v['ndcg']:.3f} | {v['hitRate']:.3f} | {v['coverage']:.1%} |")
        lines.append("")
    lines += ["**Khởi đầu lạnh (cold start):** người mua test chỉ được giữ n sản phẩm gần nhất trong lịch sử, giả lập người mới đăng ký. "
              "n = 0 là chưa biết gì: mọi cách đều quay về hàng bán chạy (mô hình có sẵn phần độ phổ biến cho trường hợp này). NDCG@10:", "",
              "| Sản phẩm đã biết | Người mua | " + " | ".join(n for _, n in names) + " |", "|---|---|" + "---|" * len(names)]
    for c in b["coldStart"]:
        lines.append(f"| {c['history']} | {c['users']} | " + " | ".join(f"{c[k]['ndcg']:.3f}" for k, _ in names) + " |")
    if b.get("byHistory"):
        lines += ["", "Theo độ dài lịch sử thật của người mua test, NDCG@10:", "",
                  "| Số sản phẩm trước đó | Người mua | " + " | ".join(n for _, n in names) + " |", "|---|---|" + "---|" * len(names)]
        for g in b["byHistory"]:
            lines.append(f"| {g['group']} | {g['users']} | " + " | ".join(f"{g[k]['ndcg']:.3f}" for k, _ in names) + " |")
    lines += ["", "![](reco_eval.png)", ""]
    return lines


def summary_sentiment(r):
    """The sentiment experiment in summary.md (and PhoBERT's scores when the Colab notebook's results are there)."""
    if not r or not r.get("systems"):
        return []
    best = r["best"]
    lines = ["## Thực nghiệm phân loại cảm xúc (Tích cực / Trung lập / Tiêu cực)", "",
             f"Dữ liệu công khai **{r['dataset']}** ({r['license']}): đánh giá thật của người mua trên Điện Máy Xanh ({r['raw']['dienmayxanh']:,} câu) "
             f"và Thế Giới Di Động ({r['raw']['thegioididong']:,} câu). Nhãn theo số sao: 1-2 Tiêu cực, 3 Trung lập, 4-5 Tích cực; mô hình chỉ đọc chữ.", "",
             f"- Huấn luyện {r['sizes']['train']:,} câu, kiểm định {r['sizes']['val']:,} câu (Điện Máy Xanh, chia phân tầng 85/15). "
             "Tham số của mọi mô hình chọn theo macro-F1 trên tập kiểm định.",
             f"- Test {r['sizes']['test']:,} câu Thế Giới Di Động, một website khác mô hình chưa từng thấy. Đã bỏ {r['removedFromTest']:,} câu "
             "trùng nguyên văn với Điện Máy Xanh (hai trang cùng công ty) để tập test không bị lộ.",
             f"- Phân bố test: Tiêu cực {r['distribution']['test']['NEGATIVE']}, Trung lập {r['distribution']['test']['NEUTRAL']}, "
             f"Tích cực {r['distribution']['test']['POSITIVE']}: lệch lớp, nên dùng **macro-F1** làm chỉ số chính (accuracy dễ đánh lừa).", "",
             "| Cách phân loại | Tham số chọn | Accuracy | Macro-F1 | KTC 95% macro-F1 | F1 Tiêu cực | F1 Trung lập | F1 Tích cực | Đúng trên câu viết tay Shoppi |",
             "|---|---|---|---|---|---|---|---|---|"]
    for name, v in r["systems"].items():
        t, ci, pc = v["test"], r["bootstrap"]["ci95"][name], v["test"]["perClass"]
        bold = (lambda x: f"**{x}**") if name == best else (lambda x: x)
        f1 = f"{t['macroF1']:.3f}"
        lines.append(f"| {bold(name)} | {v['setting']} | {t['accuracy']:.1%} | {bold(f1)} | "
                     f"[{ci[0]:.3f}; {ci[1]:.3f}] | {pc['NEGATIVE']['f1']:.3f} | {pc['NEUTRAL']['f1']:.3f} | {pc['POSITIVE']['f1']:.3f} | "
                     f"{v['handwritten']['accuracy']:.1%} |")
    phobert = {}
    try:
        with open(os.path.join(FINETUNE_DATA, "phobert_sentiment.json"), encoding="utf-8") as f:
            phobert = json.load(f)
    except (OSError, ValueError):
        pass
    if phobert.get("test"):
        t = phobert["test"]
        lines.append(f"| PhoBERT tinh chỉnh (Colab GPU) | {phobert.get('model', 'vinai/phobert-base-v2')} | {t['accuracy']:.1%} | {t['macroF1']:.3f} | - | "
                     f"{t['perClass']['NEGATIVE']['f1']:.3f} | {t['perClass']['NEUTRAL']['f1']:.3f} | {t['perClass']['POSITIVE']['f1']:.3f} | - |")
    b = r["systems"][best]["test"]["perClass"]
    lines += ["", f"**{best}** (tốt nhất trên tập kiểm định), từng lớp trên tập test:", "", "| Lớp | Precision | Recall | F1 | Số câu |", "|---|---|---|---|---|"]
    for k in sentiment_bench.LABELS:
        lines.append(f"| {sentiment_bench.LABEL_VI[k]} | {b[k]['precision']:.3f} | {b[k]['recall']:.3f} | {b[k]['f1']:.3f} | {b[k]['support']} |")
    lines += ["", "So sánh ghép cặp (bootstrap 1000 lần trên tập test), macro-F1 của mô hình tốt nhất trừ đi mô hình khác:", ""]
    for name, d in r["bootstrap"]["lead"].items():
        verdict = "khác biệt có ý nghĩa thống kê" if d["significant"] else "khoảng chứa 0, **không kết luận được bên nào hơn**"
        lines.append(f"- so với {name}: {d['diff']:+.3f}, KTC 95% [{d['ci95'][0]:+.3f}; {d['ci95'][1]:+.3f}]: {verdict}")
    g = r["generatedOnly"]
    lines += ["", f"**Dữ liệu sinh so với dữ liệu thật:** cùng thuật toán ({g['algorithm']}) nhưng chỉ học {g['samples']} đánh giá do Shoppi tự sinh "
                  f"thì trên đánh giá thật Thế Giới Di Động chỉ đạt macro-F1 {g['test']['macroF1']:.3f} (học dữ liệu thật: "
                  f"{r['systems'][best]['test']['macroF1']:.3f}). Dữ liệu sinh đủ để khởi động, nhưng cần dữ liệu thật để mô hình hiểu cách người mua viết.", "",
              "Lớp Trung lập khó nhất: đánh giá 3 sao thường vừa khen vừa chê, và nhãn lấy từ số sao nên có nhiễu.", "",
              "![](sentiment.png)", ""]
    if r.get("errors"):
        lines += ["Một số câu mô hình đoán sai (phân tích lỗi):", "", "| Câu | Thực tế | Máy đoán |", "|---|---|---|"]
        for e in r["errors"][:6]:
            text = e["text"].replace("|", "/").replace("\n", " ")
            lines.append(f"| {text} | {sentiment_bench.LABEL_VI[e['gold']]} | {sentiment_bench.LABEL_VI[e['pred']]} |")
        lines.append("")
    return lines


def summary_language(results):
    """The two language models in summary.md, with the fine-tuned LLM's scores when the notebook's results are there."""
    lines = []
    sets = (("test_seen", "Sản phẩm mới, cách viết đã học"), ("test_unseen", "Sản phẩm mới, cách viết chưa học"), ("handwritten", "Câu viết tay"))
    llm = {}
    try:
        with open(os.path.join(FINETUNE_DATA, "llm_results.json"), encoding="utf-8") as f:
            llm = json.load(f)
    except (OSError, ValueError):
        pass
    r = results.get("nlu")
    if r and r.get("report"):
        pol = r["policy"]
        lines += ["## Hiểu câu hỏi của người mua (mô hình tự huấn luyện)", "",
                  f"{r['samples']} câu hỏi sinh từ {r['categories']} danh mục sản phẩm trên sàn. Danh mục: TF-IDF + hồi quy logistic; "
                  "thông số và giá: phân loại từng con số theo ngữ cảnh rồi đọc đơn vị bằng luật cố định; nhu cầu: hồi quy logistic theo từng nhu cầu. "
                  f"Cách kết hợp với luật chọn trên tập kiểm định (có cách viết riêng, không có trong huấn luyện lẫn test): **{POLICY_NAMES[pol]}**; "
                  f"nhu cầu: {POLICY_NAMES[r['prefsPolicy']]}; tin danh mục khi xác suất ≥ {r['threshold']}.", "",
                  "| Bộ test | Số câu | Danh mục: tìm từ khóa | Danh mục: mô hình | **Kết hợp** | Thông số/giá F1: luật | Mô hình | **Đang dùng** | Nhu cầu F1: luật | Đang dùng |",
                  "|---|---|---|---|---|---|---|---|---|---|"]
        for k, name in sets:
            x = r["report"].get(k)
            if x:
                c = x["category"]
                lines.append(f"| {name} | {x['n']} | {c['keyword']:.1%} | {c['model']:.1%} | **{c['combined']:.1%}** | {x['slots']['rules']['f1']:.3f} | "
                             f"{x['slots']['model']['f1']:.3f} | **{x['slots'][pol]['f1']:.3f}** | {x['prefs']['rules']['f1']:.3f} | {x['prefs'][r['prefsPolicy']]['f1']:.3f} |")
        if llm.get("queries"):
            q = llm["queries"]
            lines += ["", f"LLM tinh chỉnh ({llm.get('model', 'Qwen2.5')}, LoRA, notebook Colab) trên cùng bộ câu viết tay: "
                          f"danh mục {q.get('category', 0):.1%}, thông số/giá F1 {q.get('slots_f1', 0):.3f}."]
        lines += ["", "![](nlu.png)", ""]
    r = results.get("specs")
    if r and r.get("report"):
        pol = r["policy"]
        lines += ["## Đọc thông số trong mô tả sản phẩm (mô hình tự huấn luyện)", "",
                  f"{r['samples']} mô tả sinh theo nhiều kiểu người bán viết. Phân loại từng con số theo dòng và từ xung quanh "
                  "(RAM / bộ nhớ / pin / màn hình / camera / công suất / dung tích / không phải). "
                  f"Cách kết hợp chọn trên tập kiểm định: **{POLICY_NAMES[pol]}**.", "",
                  "| Bộ test | Số mô tả | Luật | Mô hình | Luật + mô hình bù | Mô hình + luật bù |", "|---|---|---|---|---|---|"]
        for k, name in sets:
            x = r["report"].get(k)
            if x:
                sc = x["scores"]
                lines.append(f"| {name} | {x['n']} | {sc['rules']['f1']:.3f} | {sc['model']['f1']:.3f} | {sc['rules+model']['f1']:.3f} | {sc['model+rules']['f1']:.3f} |")
        if llm.get("specs"):
            lines += ["", f"LLM tinh chỉnh trên cùng mô tả viết tay: F1 {llm['specs'].get('f1', 0):.3f}."]
        lines += ["", "![](specs.png)", ""]
    return lines


def reload_service():
    try:
        req = urllib.request.Request(AI_URL.rstrip("/") + "/reload", method="POST")
        with urllib.request.urlopen(req, timeout=10) as r:
            print(f"→ dịch vụ AI ({AI_URL}) đã nạp mô hình mới: {json.loads(r.read())}")
    except Exception:
        print(f"→ dịch vụ AI chưa chạy ({AI_URL}): lần sau khởi động nó sẽ tự dùng mô hình mới")


if __name__ == "__main__":
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")  # Vietnamese in the Windows console
    every = ("reco", "churn", "fraud", "reviews", "sentiment", "vision", "nlu", "specs")
    wanted = [a for a in sys.argv[1:] if a in every] or list(every)
    results = {}
    with connect() as db:
        for name, fn in (("reco", train_reco), ("churn", train_churn), ("fraud", train_fraud), ("reviews", train_reviews), ("sentiment", train_sentiment),
                         ("vision", train_vision),
                         ("nlu", train_nlu), ("specs", train_specs)):
            if name in wanted:
                results[name] = fn(db)
    # keep the sections not trained this time, so summary.md always shows every model
    saved = os.path.join(REPORTS, "results.json")
    try:
        with open(saved, encoding="utf-8") as f:
            results = {**json.load(f), **results}
    except (OSError, ValueError):
        pass
    try:
        text = json.dumps(results, ensure_ascii=False, default=lambda o: o.item() if hasattr(o, "item") else str(o))
        with open(saved, "w", encoding="utf-8") as f:
            f.write(text)
    except (TypeError, ValueError) as e:
        print(f"(không lưu được {saved}: {e})")
    write_summary(results)
    reload_service()
