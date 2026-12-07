"""
Sơ đồ ERD cốt lõi của Shoppi (12 bảng của luồng mua bán chính) cho báo cáo.
Tên bảng, cột, kiểu dữ liệu và khóa ngoại lấy đúng từ CSDL "marketplace" (PostgreSQL);
mỗi bảng chỉ vẽ khóa chính, khóa ngoại và vài cột quan trọng.

    python docs/erd/ve_erd.py        ->  docs/erd/erd-cot-loi.svg và erd-cot-loi.png (qua Edge headless)
"""
import os
import shutil
import subprocess
from html import escape

HERE = os.path.dirname(os.path.abspath(__file__))

# ---- bảng: (tên, x-cột, y, [(cột, kiểu, khóa)]) -- khóa: PK | FK | PF (vừa PK vừa FK) | '' ----
T = {
    "categories": [("id", "bigint", "PK"), ("parent_id", "bigint", "FK"), ("name", "varchar(255)", ""),
                   ("sort_order", "integer", ""), ("active", "boolean", "")],
    "product_variants": [("id", "bigint", "PK"), ("product_id", "bigint", "FK"), ("name", "varchar(255)", ""),
                         ("option1", "varchar(40)", ""), ("option2", "varchar(40)", ""),
                         ("extra_price", "numeric(38,2)", ""), ("stock", "integer", "")],
    "products": [("id", "bigint", "PK"), ("shop_id", "bigint", "FK"), ("category_id", "bigint", "FK"),
                 ("name", "varchar(255)", ""), ("price", "numeric(12,2)", ""), ("stock", "integer", ""),
                 ("sold_count", "integer", ""), ("rating_avg", "double precision", ""),
                 ("moderation_status", "varchar(20)", ""), ("active", "boolean", "")],
    "cart_items": [("id", "bigint", "PK"), ("user_id", "bigint", "FK"), ("product_id", "bigint", "FK"),
                   ("variant_id", "bigint", "FK"), ("quantity", "integer", "")],
    "reviews": [("id", "bigint", "PK"), ("buyer_id", "bigint", "FK"), ("product_id", "bigint", "FK"),
                ("order_item_id", "bigint", "FK"), ("rating", "integer", ""), ("comment", "varchar(2000)", ""),
                ("seller_reply", "varchar(255)", ""), ("created_at", "timestamp", "")],
    "shops": [("id", "bigint", "PK"), ("seller_id", "bigint", "FK"), ("name", "varchar(255)", ""),
              ("province", "varchar(255)", ""), ("status", "varchar(20)", ""), ("verified", "boolean", ""),
              ("created_at", "timestamp", "")],
    "users": [("id", "bigint", "PK"), ("email", "varchar(255)", ""), ("password", "varchar(255)", ""),
              ("full_name", "varchar(255)", ""), ("phone", "varchar(255)", ""), ("role", "varchar(255)", ""),
              ("enabled", "boolean", ""), ("created_at", "timestamp", "")],
    "order_items": [("id", "bigint", "PK"), ("order_id", "bigint", "FK"), ("product_id", "bigint", "FK"),
                    ("variant_id", "bigint", ""), ("product_name_snapshot", "varchar(255)", ""),
                    ("price_at_purchase", "numeric(12,2)", ""), ("quantity", "integer", "")],
    "vouchers": [("id", "bigint", "PK"), ("shop_id", "bigint", "FK"), ("code", "varchar(255)", ""),
                 ("scope", "varchar(255)", ""), ("type", "varchar(20)", ""), ("discount_value", "numeric(12,2)", ""),
                 ("min_order_amount", "numeric(38,2)", ""), ("start_at", "timestamp", ""), ("end_at", "timestamp", "")],
    "orders": [("id", "bigint", "PK"), ("buyer_id", "bigint", "FK"), ("shop_id", "bigint", "FK"),
               ("voucher_id", "bigint", "FK"), ("platform_voucher_id", "bigint", "FK"), ("code", "varchar(255)", ""),
               ("status", "varchar(255)", ""), ("subtotal", "numeric(12,2)", ""), ("shipping_fee", "numeric(12,2)", ""),
               ("total", "numeric(12,2)", ""), ("created_at", "timestamp", "")],
    "payments": [("id", "bigint", "PK"), ("order_id", "bigint", "FK"), ("method", "varchar(255)", ""),
                 ("amount", "numeric(12,2)", ""), ("status", "varchar(255)", ""), ("gateway_txn_ref", "varchar(40)", ""),
                 ("paid_at", "timestamp", "")],
    "return_requests": [("id", "bigint", "PK"), ("order_id", "bigint", "FK"), ("type", "varchar(20)", ""),
                        ("reason", "varchar(20)", ""), ("status", "varchar(20)", ""),
                        ("refund_amount", "numeric(12,2)", ""), ("created_at", "timestamp", "")],
}

W, GAP, HEAD, ROW, MARGIN = 260, 150, 50, 23, 40
COLX = [MARGIN + i * (W + GAP) for i in range(5)]
POS = {  # bảng -> (cột lưới, y)
    "categories": (0, 40), "product_variants": (0, 330),
    "products": (1, 40), "cart_items": (1, 390), "reviews": (1, 600),
    "shops": (2, 95), "users": (2, 360), "order_items": (2, 640),
    "vouchers": (3, 40), "orders": (3, 420),
    "payments": (4, 250), "return_requests": (4, 560),
}

# quan hệ: (bảng con, cột FK, bảng cha, 1-1?) -- bảng cha luôn nối vào cột id
REL = [
    ("categories", "parent_id", "categories", False),
    ("products", "category_id", "categories", False),
    ("product_variants", "product_id", "products", False),
    ("cart_items", "variant_id", "product_variants", False),
    ("products", "shop_id", "shops", False),
    ("cart_items", "product_id", "products", False),
    ("reviews", "product_id", "products", False),
    ("order_items", "product_id", "products", False),
    ("cart_items", "user_id", "users", False),
    ("reviews", "buyer_id", "users", False),
    ("reviews", "order_item_id", "order_items", False),
    ("shops", "seller_id", "users", True),
    ("vouchers", "shop_id", "shops", False),
    ("orders", "shop_id", "shops", False),
    ("orders", "buyer_id", "users", False),
    ("order_items", "order_id", "orders", False),
    ("orders", "voucher_id", "vouchers", False),
    ("orders", "platform_voucher_id", "vouchers", False),
    ("payments", "order_id", "orders", True),
    ("return_requests", "order_id", "orders", False),
]


def box(t):
    c, y = POS[t]
    return COLX[c], y, W, HEAD + ROW * len(T[t])


def row_y(t, col):
    x, y, w, h = box(t)
    i = [c for c, _, _ in T[t]].index(col)
    return y + HEAD + ROW * i + ROW / 2


def draw_table(t):
    x, y, w, h = box(t)
    out = [f'<g><rect x="{x+3}" y="{y+3}" width="{w}" height="{h}" rx="4" fill="#00000014"/>',
           f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="4" fill="white" stroke="#9aa5b1" stroke-width="1.2"/>',
           f'<path d="M{x} {y+HEAD} V{y+4} a4 4 0 0 1 4 -4 H{x+w-4} a4 4 0 0 1 4 4 V{y+HEAD} Z" fill="#326690"/>',
           f'<text x="{x+12}" y="{y+19}" font-size="11" fill="#cfe0f0">public</text>',
           # biểu tượng bảng
           f'<g transform="translate({x+12},{y+27})"><rect width="14" height="12" rx="1.5" fill="none" stroke="white" stroke-width="1.3"/>'
           f'<line x1="0" y1="4" x2="14" y2="4" stroke="white" stroke-width="1.3"/><line x1="7" y1="4" x2="7" y2="12" stroke="white" stroke-width="1"/></g>',
           f'<text x="{x+33}" y="{y+38}" font-size="14.5" font-weight="700" fill="white">{t}</text>']
    for i, (col, typ, key) in enumerate(T[t]):
        ry = y + HEAD + ROW * i
        if i % 2:
            out.append(f'<rect x="{x+1}" y="{ry}" width="{w-2}" height="{ROW}" fill="#f5f8fb"/>')
        if i:
            out.append(f'<line x1="{x}" y1="{ry}" x2="{x+w}" y2="{ry}" stroke="#e6eaee"/>')
        if key:
            color = {"PK": "#d4a017", "FK": "#5b7fa6"}[key]
            out.append(f'<rect x="{x+8}" y="{ry+5}" width="22" height="13" rx="3" fill="{color}"/>'
                       f'<text x="{x+19}" y="{ry+15}" font-size="9" font-weight="700" fill="white" text-anchor="middle">{key}</text>')
        weight = ' font-weight="700"' if key == "PK" else ""
        out.append(f'<text x="{x+36}" y="{ry+16}" font-size="12.5"{weight} fill="#1f2933">{escape(col)}</text>'
                   f'<text x="{x+w-10}" y="{ry+16}" font-size="11.5" fill="#7b8794" text-anchor="end">{escape(typ)}</text>')
    out.append("</g>")
    return "\n".join(out)


def many(x, y, d):   # chân chim (nhiều) ở mép bảng x, hướng d = +1 (đường đi sang phải) / -1
    tip = x + d * 14
    return (f'<path d="M{tip} {y} L{x} {y-7} M{tip} {y} L{x} {y} M{tip} {y} L{x} {y+7}" stroke="#4a5568" stroke-width="1.4" fill="none"/>'
            f'<line x1="{x+d*18}" y1="{y-6}" x2="{x+d*18}" y2="{y+6}" stroke="#4a5568" stroke-width="1.4"/>')


def one(x, y, d):    # hai vạch (đúng một)
    return "".join(f'<line x1="{x+d*k}" y1="{y-7}" x2="{x+d*k}" y2="{y+7}" stroke="#4a5568" stroke-width="1.4"/>' for k in (8, 13))


def draw_relations():
    lanes = {}   # gutter (giữa cột g và g+1, hoặc lề trái -1) -> số làn đã dùng
    out = []

    def lane(g):
        n = lanes.get(g, 0)
        lanes[g] = n + 1
        left = COLX[g] + W if g >= 0 else MARGIN - 0
        if g < 0:
            return MARGIN - 18 - 0 * n
        return left + 30 + n * 13

    # vòng trong cùng cột lấy làn sát bảng trước, đường sang cột khác ở xa hơn
    for child, fk, parent, one_one in sorted(REL, key=lambda r: POS[r[0]][0] != POS[r[2]][0]):
        cx, cy, _, _ = box(child)
        px, py, _, _ = box(parent)
        y1, y2 = row_y(child, fk), row_y(parent, "id")
        c1, c2 = POS[child][0], POS[parent][0]
        if c1 == c2:   # cùng cột: vòng ra mép phải (bảng categories tự tham chiếu: mép phải cũng được)
            g = c1
            xs = xe = cx + W
            lx = lane(g)
            d1 = d2 = 1
        elif c2 > c1:  # cha ở bên phải
            xs, xe = cx + W, px
            lx = lane(c1)
            d1, d2 = 1, -1
        else:          # cha ở bên trái
            xs, xe = cx, px + W
            lx = lane(c2)
            d1, d2 = -1, 1
        out.append(f'<path d="M{xs} {y1} H{lx} V{y2} H{xe}" stroke="#4a5568" stroke-width="1.4" fill="none"/>')
        out.append(one(xs, y1, d1) if one_one else many(xs, y1, d1))
        out.append(one(xe, y2, d2))
    return "\n".join(out)


def legend(y):
    x = MARGIN
    return f'''<g font-size="13" fill="#1f2933">
<rect x="{x}" y="{y}" width="22" height="13" rx="3" fill="#d4a017"/><text x="{x+11}" y="{y+10}" font-size="9" font-weight="700" fill="white" text-anchor="middle">PK</text>
<text x="{x+30}" y="{y+11}">Khóa chính</text>
<rect x="{x+120}" y="{y}" width="22" height="13" rx="3" fill="#5b7fa6"/><text x="{x+131}" y="{y+10}" font-size="9" font-weight="700" fill="white" text-anchor="middle">FK</text>
<text x="{x+150}" y="{y+11}">Khóa ngoại</text>
<line x1="{x+250}" y1="{y+6}" x2="{x+310}" y2="{y+6}" stroke="#4a5568" stroke-width="1.4"/>{one(x+310, y+6, -1)}{many(x+250, y+6, 1)}
<text x="{x+320}" y="{y+11}">Một – nhiều (1-N)</text>
<line x1="{x+470}" y1="{y+6}" x2="{x+530}" y2="{y+6}" stroke="#4a5568" stroke-width="1.4"/>{one(x+530, y+6, -1)}{one(x+470, y+6, 1)}
<text x="{x+540}" y="{y+11}">Một – một (1-1)</text>
<text x="{x+680}" y="{y+11}" fill="#7b8794">Mỗi bảng chỉ thể hiện khóa và các cột chính; đầy đủ ở Phụ lục.</text>
</g>'''


def main():
    bottom = max(box(t)[1] + box(t)[3] for t in T)
    width, height = COLX[-1] + W + MARGIN, bottom + 70
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" viewBox="0 0 {width} {height}" '
           f'font-family="Segoe UI, Arial, sans-serif"><rect width="100%" height="100%" fill="white"/>\n'
           + draw_relations() + "\n" + "\n".join(draw_table(t) for t in T) + "\n" + legend(bottom + 35) + "\n</svg>")
    svg_path = os.path.join(HERE, "erd-cot-loi.svg")
    with open(svg_path, "w", encoding="utf-8") as f:
        f.write(svg)
    html = os.path.join(HERE, "_render.html")
    with open(html, "w", encoding="utf-8") as f:
        f.write(f'<html><body style="margin:0;overflow:hidden">{svg}</body></html>')
    edge = shutil.which("msedge") or r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe"
    png = os.path.join(HERE, "erd-cot-loi.png")
    subprocess.run([edge, "--headless", "--disable-gpu", "--hide-scrollbars", "--force-device-scale-factor=2",
                    f"--window-size={width},{height}", f"--screenshot={png}", "file:///" + html.replace("\\", "/")],
                   check=True, capture_output=True)
    os.remove(html)
    print(svg_path, png, f"{width}x{height} (PNG x2)")


if __name__ == "__main__":
    main()
