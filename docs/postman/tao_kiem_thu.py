"""
Sinh bộ kiểm thử Postman (Shoppi-KiemThu.postman_collection.json): các ca chạy nối tiếp nhau, mỗi ca có pm.test.

    python docs/postman/tao_kiem_thu.py
    npx -p newman -p newman-reporter-htmlextra newman run docs/postman/Shoppi-KiemThu.postman_collection.json \
        -r cli,htmlextra --reporter-htmlextra-export docs/postman/bao-cao-kiem-thu.html

Dùng tài khoản demo có sẵn (không đăng ký mới, vì đăng ký cần captcha): người mua buyer31, người mua buyer32,
người bán seller.bachhoa (shop có hàng đang bán), admin. Mỗi lần chạy tạo 2 đơn COD nhỏ của buyer31:
một đơn bị hủy (kho được trả lại), một đơn đi hết luồng Chờ xác nhận -> Đã giao.
"""
import json
import os
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))


def req(name, method, path, tests, body=None, token=None, pre=None, desc=None):
    headers = [{"key": "Content-Type", "value": "application/json"}] if body is not None else []
    if token:
        headers.append({"key": "Authorization", "value": "Bearer {{" + token + "}}"})
    raw = "{{baseUrl}}" + path
    path_part, _, query = path.partition("?")
    url = {"raw": raw, "host": ["{{baseUrl}}"], "path": [p for p in path_part.strip("/").split("/") if p]}
    if query:
        url["query"] = [dict(zip(("key", "value"), q.split("=", 1))) for q in query.split("&")]
    r = {"method": method, "header": headers, "url": url}
    if body is not None:
        raw_body = body if isinstance(body, str) else json.dumps(body, ensure_ascii=False, indent=2)
        r["body"] = {"mode": "raw", "raw": raw_body, "options": {"raw": {"language": "json"}}}
    if desc:
        r["description"] = desc
    ev = [{"listen": "test", "script": {"type": "text/javascript", "exec": tests.strip("\n").split("\n")}}]
    if pre:
        ev.insert(0, {"listen": "prerequest", "script": {"type": "text/javascript", "exec": pre.strip("\n").split("\n")}})
    return {"name": name, "event": ev, "request": r}


def folder(name, items, desc=""):
    return {"name": name, "description": desc, "item": items}


# ============================================================ 1. Xác thực & phân quyền
auth = folder("1. Xác thực & phân quyền", [
    req("TC01 Đăng nhập admin đúng mật khẩu", "POST", "/auth/login", """
pm.test("200 OK", () => pm.response.to.have.status(200));
const r = pm.response.json();
pm.test("Có JWT và vai trò ADMIN", () => { pm.expect(r.token).to.be.a("string").and.not.empty; pm.expect(r.role).to.eql("ADMIN"); });
pm.collectionVariables.set("adminToken", r.token);
""", body={"email": "{{adminEmail}}", "password": "{{adminPassword}}"}),
    req("TC02 Đăng nhập sai mật khẩu bị từ chối", "POST", "/auth/login", """
pm.test("401 Unauthorized", () => pm.response.to.have.status(401));
pm.test("Không trả token", () => pm.expect(pm.response.json().token).to.be.undefined);
pm.test("Thông báo không tiết lộ email có tồn tại hay không", () => pm.expect(pm.response.json().message).to.eql("Sai email hoặc mật khẩu"));
""", body={"email": "{{buyerEmail}}", "password": "sai-mat-khau"}),
    req("TC03 Đăng nhập người mua", "POST", "/auth/login", """
pm.test("200 OK", () => pm.response.to.have.status(200));
const r = pm.response.json();
pm.test("Vai trò BUYER", () => pm.expect(r.role).to.eql("BUYER"));
pm.collectionVariables.set("buyerToken", r.token);
""", body={"email": "{{buyerEmail}}", "password": "{{demoPassword}}"}),
    req("TC04 Đăng nhập người mua thứ hai", "POST", "/auth/login", """
pm.test("200 OK", () => pm.response.to.have.status(200));
pm.collectionVariables.set("buyer2Token", pm.response.json().token);
""", body={"email": "{{buyer2Email}}", "password": "{{demoPassword}}"}),
    req("TC05 Đăng nhập người bán", "POST", "/auth/login", """
pm.test("200 OK", () => pm.response.to.have.status(200));
const r = pm.response.json();
pm.test("Vai trò SELLER", () => pm.expect(r.role).to.eql("SELLER"));
pm.collectionVariables.set("sellerToken", r.token);
""", body={"email": "{{sellerEmail}}", "password": "{{demoPassword}}"}),
    req("TC06 Xem thông tin tài khoản bằng token", "GET", "/auth/me", """
pm.test("200 OK", () => pm.response.to.have.status(200));
pm.test("Đúng tài khoản đang đăng nhập", () => pm.expect(pm.response.json().email).to.eql(pm.variables.get("buyerEmail")));
pm.test("Không trả mật khẩu", () => pm.expect(pm.response.json()).to.not.have.property("password"));
""", token="buyerToken"),
    req("TC07 Chưa đăng nhập không xem được giỏ hàng", "GET", "/cart", """
pm.test("401 Unauthorized", () => pm.response.to.have.status(401));
"""),
    req("TC08 Token giả mạo bị từ chối", "GET", "/cart", """
pm.test("401 Unauthorized", () => pm.response.to.have.status(401));
""", pre='pm.collectionVariables.set("fakeToken", "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJoYWNrZXIiLCJyb2xlIjoiQURNSU4ifQ.chu-ky-gia");', token="fakeToken"),
    req("TC09 Người mua không vào được API quản trị", "GET", "/admin/users", """
pm.test("403 Forbidden", () => pm.response.to.have.status(403));
""", token="buyerToken"),
    req("TC10 Người mua không vào được API người bán", "GET", "/seller/orders", """
pm.test("403 Forbidden", () => pm.response.to.have.status(403));
""", token="buyerToken"),
    req("TC11 Người bán không vào được API quản trị", "GET", "/admin/settings", """
pm.test("403 Forbidden", () => pm.response.to.have.status(403));
""", token="sellerToken"),
    req("TC12 Admin xem danh sách người dùng", "GET", "/admin/users?size=5", """
pm.test("200 OK", () => pm.response.to.have.status(200));
const r = pm.response.json();
const items = Array.isArray(r) ? r : r.items;
pm.test("Có danh sách người dùng", () => pm.expect(items).to.be.an("array").that.is.not.empty);
""", token="adminToken"),
])

# ============================================================ 2. Captcha & quên mật khẩu
captcha = folder("2. Captcha (chống bot) & quên mật khẩu", [
    req("TC13 Lấy captcha kéo mảnh ghép", "GET", "/auth/captcha", """
pm.test("200 OK", () => pm.response.to.have.status(200));
const c = pm.response.json();
// môi trường CI chạy với captcha tắt (APP_CAPTCHA_ENABLED=false): các ca captcha được đánh dấu bỏ qua
pm.collectionVariables.set("captchaOn", String(c.enabled !== false));
const t = c.enabled !== false ? pm.test : pm.test.skip;
t("Có ảnh nền và mảnh ghép dạng PNG", () => {
  pm.expect(c.image).to.match(/^data:image\\/png;base64,/);
  pm.expect(c.piece).to.match(/^data:image\\/png;base64,/);
});
t("Không gửi đáp án (vị trí x) cho trình duyệt", () => pm.expect(c).to.not.have.property("x"));
pm.collectionVariables.set("captchaId", c.id || "");
"""),
    req("TC14 Đăng ký không qua captcha bị chặn", "POST", "/auth/register", """
const t = pm.variables.get("captchaOn") === "true" ? pm.test : pm.test.skip;
t("400 Bad Request", () => pm.response.to.have.status(400));
t("Yêu cầu hoàn thành bước xác minh", () => pm.expect(pm.response.json().message).to.include("xác minh"));
""", body={"email": "postman-{{$timestamp}}@test.local", "password": "Test@12345", "fullName": "Postman Test"}),
    req("TC15 Kéo sai vị trí thì không được cấp token", "POST", "/auth/captcha/verify", """
const t = pm.variables.get("captchaOn") === "true" ? pm.test : pm.test.skip;
t("200 OK", () => pm.response.to.have.status(200));
t("ok = false, không có token", () => { pm.expect(pm.response.json().ok).to.eql(false); pm.expect(pm.response.json().token).to.be.undefined; });
""", body={"id": "{{captchaId}}", "x": 1, "durationMs": 900, "trail": [0, 1, 1, 1]}),
    req("TC16 Mỗi captcha chỉ thử được 1 lần", "POST", "/auth/captcha/verify", """
const t = pm.variables.get("captchaOn") === "true" ? pm.test : pm.test.skip;
t("Lần thứ hai bị từ chối (ảnh đã bị hủy)", () => pm.expect(pm.response.json().ok).to.eql(false));
""", body={"id": "{{captchaId}}", "x": 150, "durationMs": 900, "trail": [0, 40, 80, 120, 150]}),
    req("TC17 Quên mật khẩu không qua captcha bị chặn (không gửi email)", "POST", "/auth/forgot-password", """
const t = pm.variables.get("captchaOn") === "true" ? pm.test : pm.test.skip;
t("400 Bad Request", () => pm.response.to.have.status(400));
""", body={"email": "{{buyerEmail}}"}),
    req("TC18 Mã đặt lại mật khẩu sai bị từ chối", "POST", "/auth/reset-password/verify-code", """
pm.test("4xx", () => pm.expect(pm.response.code).to.be.within(400, 499));
""", body={"email": "{{buyerEmail}}", "code": "000000"}),
])

# ============================================================ 3. Sản phẩm
products = folder("3. Danh mục, sản phẩm & tìm kiếm", [
    req("TC19 Danh sách danh mục", "GET", "/categories", """
pm.test("200 OK", () => pm.response.to.have.status(200));
pm.test("Có ít nhất 1 danh mục, có tên", () => { const d = pm.response.json(); pm.expect(d).to.be.an("array").that.is.not.empty; pm.expect(d[0]).to.have.property("name"); });
"""),
    req("TC20 Người bán chọn 1 sản phẩm đang bán để kiểm thử", "GET", "/seller/products", """
pm.test("200 OK", () => pm.response.to.have.status(200));
const p = pm.response.json().find(x => x.active && x.moderationStatus === "APPROVED" && x.stock >= 20 && !(x.variants || []).length);
pm.test("Shop có sản phẩm đang bán, còn hàng", () => pm.expect(p).to.not.be.undefined);
pm.collectionVariables.set("productId", p.id);
""", token="sellerToken"),
    req("TC21 Xem chi tiết sản phẩm", "GET", "/products/{{productId}}", """
pm.test("200 OK", () => pm.response.to.have.status(200));
const p = pm.response.json();
pm.test("Đủ thông tin tên, giá, tồn kho", () => { pm.expect(p.name).to.be.a("string"); pm.expect(Number(p.price)).to.be.above(0); pm.expect(p.stock).to.be.a("number"); });
pm.collectionVariables.set("stockBefore", p.stock);
pm.collectionVariables.set("productPrice", Number(p.price));
"""),
    req("TC22 Sản phẩm không tồn tại", "GET", "/products/999999999", """
pm.test("404 Not Found", () => pm.response.to.have.status(404));
pm.test("Có thông báo lỗi tiếng Việt", () => pm.expect(pm.response.json().message).to.be.a("string").and.not.empty);
"""),
    req("TC23 Tìm kiếm theo từ khóa", "GET", "/products/search?q=thạch&size=5", """
pm.test("200 OK", () => pm.response.to.have.status(200));
const r = pm.response.json();
pm.test("Kết quả phân trang, có sản phẩm", () => { pm.expect(r.items).to.be.an("array").that.is.not.empty; pm.expect(r).to.have.property("totalItems"); });
"""),
    req("TC24 Lọc theo khoảng giá", "GET", "/products/search?minPrice=100000&maxPrice=200000&size=20", """
pm.test("200 OK", () => pm.response.to.have.status(200));
pm.test("Mọi sản phẩm (không tính quảng cáo) nằm trong khoảng giá", () => {
  pm.response.json().items.filter(p => !p.sponsored).forEach(p => pm.expect(Number(p.price)).to.be.within(100000, 200000));
});
"""),
])

# ============================================================ 4. Giỏ hàng & đặt hàng
checkout_body = {"shops": [{"cartItemIds": ["{{cartItemId}}"]}], "addressId": "{{addressId}}", "paymentMethod": "COD", "note": "[Kiểm thử Postman]"}


def fix(b):  # raw body text with the ids as numbers ({{biến}} không có ngoặc kép)
    return json.dumps(b, ensure_ascii=False, indent=2).replace('"{{cartItemId}}"', "{{cartItemId}}").replace('"{{addressId}}"', "{{addressId}}")


orders = folder("4. Giỏ hàng & đặt hàng", [
    req("TC25 Lấy địa chỉ giao hàng của người mua", "GET", "/buyer/addresses", """
pm.test("200 OK", () => pm.response.to.have.status(200));
const a = pm.response.json();
pm.test("Có ít nhất 1 địa chỉ", () => pm.expect(a).to.be.an("array").that.is.not.empty);
pm.collectionVariables.set("addressId", (a.find(x => x.default) || a[0]).id);
""", token="buyerToken"),
    req("TC26 Thêm vào giỏ quá số lượng tồn kho bị từ chối", "POST", "/cart", """
pm.test("400 Bad Request", () => pm.response.to.have.status(400));
pm.test("Báo vượt tồn kho", () => pm.expect(pm.response.json().message).to.include("tồn kho"));
""", body='{"productId": {{productId}}, "quantity": 1000000}', token="buyerToken"),
    req("TC27 Thêm vào giỏ số lượng âm bị từ chối", "POST", "/cart", """
pm.test("400 Bad Request", () => pm.response.to.have.status(400));
pm.test("Chỉ ra trường quantity sai", () => pm.expect(pm.response.json().errors).to.have.property("quantity"));
""", body='{"productId": {{productId}}, "quantity": -1}', token="buyerToken"),
    req("TC28 Thêm 2 sản phẩm vào giỏ", "POST", "/cart", """
pm.test("200 OK", () => pm.response.to.have.status(200));
const c = pm.response.json();
pm.test("Đúng sản phẩm, còn hàng", () => { pm.expect(c.productId).to.eql(Number(pm.variables.get("productId"))); pm.expect(c.available).to.eql(true); });
pm.collectionVariables.set("cartItemId", c.id);
""", body='{"productId": {{productId}}, "quantity": 2}', token="buyerToken"),
    req("TC29 Xem trước đơn hàng: tính tiền đúng", "POST", "/orders/preview", """
pm.test("200 OK", () => pm.response.to.have.status(200));
const p = pm.response.json();
const price = Number(pm.variables.get("productPrice"));
pm.test("Tiền hàng = 2 x đơn giá", () => pm.expect(Number(p.merchandiseTotal)).to.eql(2 * price));
pm.test("Tổng = tiền hàng + phí ship - các khoản giảm", () => {
  const expected = Number(p.merchandiseTotal) + Number(p.shippingFeeTotal) - Number(p.shippingDiscountTotal) - Number(p.shopDiscountTotal)
    - Number(p.comboDiscountTotal) - Number(p.platformDiscountTotal) - Number(p.coinDiscountTotal);
  pm.expect(Number(p.total)).to.eql(expected);
});
pm.collectionVariables.set("previewTotal", Number(p.total));
""", body=fix(checkout_body), token="buyerToken"),
    req("TC30 Đặt hàng (COD)", "POST", "/orders/checkout", """
pm.test("200 OK", () => pm.response.to.have.status(200));
const o = pm.response.json().orders[0];
pm.test("Tạo 1 đơn trạng thái PENDING", () => pm.expect(o.status).to.eql("PENDING"));
pm.test("Số tiền khớp bước xem trước", () => pm.expect(Number(o.total)).to.eql(Number(pm.variables.get("previewTotal"))));
pm.collectionVariables.set("orderId", o.id);
""", body=fix(checkout_body), token="buyerToken"),
    req("TC31 Kho giảm đúng 2 sau khi đặt", "GET", "/products/{{productId}}", """
pm.test("Tồn kho = trước - 2", () => pm.expect(pm.response.json().stock).to.eql(Number(pm.variables.get("stockBefore")) - 2));
"""),
    req("TC32 Không đặt lại được giỏ hàng đã đặt", "POST", "/orders/checkout", """
pm.test("4xx", () => pm.expect(pm.response.code).to.be.within(400, 499));
""", body=fix(checkout_body), token="buyerToken"),
    req("TC33 Người mua khác không xem được đơn", "GET", "/orders/{{orderId}}", """
pm.test("4xx (403/404)", () => pm.expect(pm.response.code).to.be.within(400, 499));
""", token="buyer2Token"),
    req("TC34 Người mua xem chi tiết đơn của mình", "GET", "/orders/{{orderId}}", """
pm.test("200 OK", () => pm.response.to.have.status(200));
pm.collectionVariables.set("orderItemId", pm.response.json().items[0].id);
""", token="buyerToken"),
    req("TC35 Đánh giá trước khi nhận hàng bị từ chối", "POST", "/buyer/reviews", """
pm.test("400 Bad Request", () => pm.response.to.have.status(400));
""", body='{"orderItemId": {{orderItemId}}, "rating": 5, "comment": "Chưa nhận hàng mà đánh giá"}', token="buyerToken"),
    req("TC36 Người mua hủy đơn đang chờ xác nhận", "PATCH", "/orders/{{orderId}}/cancel", """
pm.test("2xx (204 No Content)", () => pm.expect(pm.response.code).to.be.within(200, 299));
""", body={"reason": "Kiểm thử Postman: đổi ý"}, token="buyerToken"),
    req("TC37 Hủy xong kho được trả lại", "GET", "/products/{{productId}}", """
pm.test("Tồn kho trở về như trước khi đặt", () => pm.expect(pm.response.json().stock).to.eql(Number(pm.variables.get("stockBefore"))));
"""),
    req("TC38 Không hủy một đơn 2 lần", "PATCH", "/orders/{{orderId}}/cancel", """
pm.test("4xx", () => pm.expect(pm.response.code).to.be.within(400, 499));
""", body={"reason": "lần 2"}, token="buyerToken"),
])

# ============================================================ 5. Người bán xử lý đơn
seller = folder("5. Người bán xử lý đơn", [
    req("TC39 Đặt đơn mới để người bán xử lý", "POST", "/cart", """
pm.test("200 OK", () => pm.response.to.have.status(200));
pm.collectionVariables.set("cartItemId", pm.response.json().id);
""", body='{"productId": {{productId}}, "quantity": 1}', token="buyerToken"),
    req("TC40 Đặt hàng", "POST", "/orders/checkout", """
pm.test("200 OK", () => pm.response.to.have.status(200));
pm.collectionVariables.set("orderId", pm.response.json().orders[0].id);
""", body=fix(checkout_body), token="buyerToken"),
    req("TC41 Người bán không nhảy cóc từ Chờ xác nhận sang Đã giao", "PATCH", "/seller/orders/{{orderId}}/status", """
pm.test("4xx", () => pm.expect(pm.response.code).to.be.within(400, 499));
""", body={"status": "DELIVERED"}, token="sellerToken"),
    req("TC42 Người bán xác nhận đơn", "PATCH", "/seller/orders/{{orderId}}/status", """
pm.test("200 OK", () => pm.response.to.have.status(200));
pm.test("Trạng thái CONFIRMED", () => pm.expect(pm.response.json().status).to.eql("CONFIRMED"));
""", body={"status": "CONFIRMED"}, token="sellerToken"),
    req("TC43 Người bán giao cho vận chuyển", "PATCH", "/seller/orders/{{orderId}}/status", """
pm.test("200 OK", () => pm.response.to.have.status(200));
pm.test("Trạng thái SHIPPING", () => pm.expect(pm.response.json().status).to.eql("SHIPPING"));
""", body={"status": "SHIPPING"}, token="sellerToken"),
    req("TC44 Đơn đang giao thì người mua không tự hủy được", "PATCH", "/orders/{{orderId}}/cancel", """
pm.test("4xx", () => pm.expect(pm.response.code).to.be.within(400, 499));
""", body={"reason": "muộn rồi"}, token="buyerToken"),
    req("TC45 Giao hàng thành công", "PATCH", "/seller/orders/{{orderId}}/status", """
pm.test("200 OK", () => pm.response.to.have.status(200));
pm.test("Trạng thái DELIVERED", () => pm.expect(pm.response.json().status).to.eql("DELIVERED"));
""", body={"status": "DELIVERED"}, token="sellerToken"),
    req("TC46 Người mua thấy đơn đã giao", "GET", "/orders/{{orderId}}", """
pm.test("200 OK", () => pm.response.to.have.status(200));
pm.test("Trạng thái DELIVERED", () => pm.expect(pm.response.json().status).to.eql("DELIVERED"));
""", token="buyerToken"),
])

# ============================================================ 6. Ví & VNPay
wallet = folder("6. Ví ShoppiPay & cổng VNPay", [
    req("TC47 Xem ví ShoppiPay", "GET", "/buyer/wallet", """
pm.test("200 OK", () => pm.response.to.have.status(200));
const w = pm.response.json();
pm.test("Có số dư và giới hạn nạp", () => { pm.expect(Number(w.balance)).to.be.at.least(0); pm.expect(w.minTopUp).to.be.below(w.maxTopUp); });
pm.collectionVariables.set("vnpayOn", String(w.vnpay));
pm.collectionVariables.set("minTopUp", w.minTopUp);
""", token="buyerToken"),
    req("TC48 Nạp dưới mức tối thiểu bị từ chối", "POST", "/buyer/wallet/top-up/vnpay", """
// VNPay chưa cấu hình: 503; đã cấu hình: 400 vì dưới mức tối thiểu. Không trường hợp nào tạo giao dịch.
pm.test("Bị từ chối (400 hoặc 503 khi chưa cấu hình VNPay)", () => pm.expect([400, 503]).to.include(pm.response.code));
""", body={"amount": 1000}, token="buyerToken"),
    req("TC49 Tạo phiên nạp tiền qua VNPay", "POST", "/buyer/wallet/top-up/vnpay", """
if (pm.variables.get("vnpayOn") === "true") {
  pm.test("200 OK", () => pm.response.to.have.status(200));
  const r = pm.response.json();
  pm.test("Link VNPay có chữ ký", () => { pm.expect(r.url).to.include("vnp_SecureHash="); pm.expect(r.txnRef).to.match(/^NAP/); });
} else {
  pm.test("VNPay chưa cấu hình: 503, không tạo giao dịch", () => pm.response.to.have.status(503));
}
""", body={"amount": 100000}, token="buyerToken"),
    req("TC50 IPN nạp ví giả mạo (sai chữ ký)", "GET", "/payments/vnpay/ipn?vnp_TxnRef=NAP2612070000001234&vnp_Amount=10000000&vnp_ResponseCode=00&vnp_TransactionStatus=00&vnp_SecureHash=gia-mao", """
pm.test("200 OK (định dạng VNPay)", () => pm.response.to.have.status(200));
pm.test("RspCode 97: Invalid Checksum, không cộng tiền", () => pm.expect(pm.response.json().RspCode).to.eql("97"));
"""),
    req("TC51 IPN thanh toán đơn giả mạo (sai chữ ký)", "GET", "/payments/vnpay/ipn?vnp_TxnRef=CK2612070000001-1&vnp_Amount=10000000&vnp_ResponseCode=00&vnp_SecureHash=gia-mao", """
pm.test("RspCode 97: Invalid Checksum", () => pm.expect(pm.response.json().RspCode).to.eql("97"));
"""),
    req("TC52 Không xem được giao dịch nạp không phải của mình", "GET", "/buyer/wallet/top-ups/NAP000000000000", """
pm.test("404 Not Found", () => pm.response.to.have.status(404));
""", token="buyerToken"),
    req("TC53 Đăng xuất", "POST", "/auth/logout", """
pm.test("2xx", () => pm.expect(pm.response.code).to.be.within(200, 299));
""", body={}, token="buyer2Token"),
    req("TC54 Token đã đăng xuất không dùng được nữa", "GET", "/auth/me", """
pm.test("401 Unauthorized", () => pm.response.to.have.status(401));
""", token="buyer2Token"),
])

collection = {
    "info": {
        "_postman_id": str(uuid.uuid5(uuid.NAMESPACE_URL, "shoppi-kiem-thu")),
        "name": "Shoppi - Kiểm thử API",
        "description": "Bộ kiểm thử tự động (pm.test) cho API Shoppi. Chạy theo thứ tự: các ca sau dùng token, mã sản phẩm, "
                       "mã đơn do ca trước lưu lại. Chạy bằng Collection Runner hoặc Newman.\n\n"
                       "Mọi request còn được kiểm tra chung: thời gian phản hồi dưới 2 giây, lỗi trả JSON có message, không có lỗi 5xx.",
        "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json",
    },
    "event": [{"listen": "test", "script": {"type": "text/javascript", "exec": [
        "// kiểm tra chung cho mọi request",
        "pm.test(\"Thời gian phản hồi < 2000ms\", () => pm.expect(pm.response.responseTime).to.be.below(2000));",
        "pm.test(\"Không lỗi máy chủ (5xx), trừ khi chủ đích chờ 503\", () => pm.expect(pm.response.code < 500 || pm.response.code === 503).to.be.true);",
        "if (pm.response.code >= 400 && pm.response.code !== 401 && pm.response.code !== 403) {",
        "  // lỗi nghiệp vụ: { message }; lỗi kiểm tra dữ liệu đầu vào: { errors: { trường: lỗi } }",
        "  pm.test(\"Lỗi trả JSON có message hoặc errors theo từng trường\", () => { const b = pm.response.json(); pm.expect(typeof b.message === \"string\" || typeof b.errors === \"object\").to.be.true; });",
        "}",
    ]}}],
    "variable": [
        {"key": "baseUrl", "value": "http://localhost:8081/api"},
        {"key": "adminEmail", "value": "admin@marketplace.local"},
        {"key": "adminPassword", "value": "Admin@123"},
        {"key": "buyerEmail", "value": "buyer31@shoppi.demo"},
        {"key": "buyer2Email", "value": "buyer32@shoppi.demo"},
        {"key": "sellerEmail", "value": "seller.bachhoa@shoppi.open"},
        {"key": "demoPassword", "value": "Demo@1234"},
    ],
    "item": [auth, captcha, products, orders, seller, wallet],
}

out = os.path.join(HERE, "Shoppi-KiemThu.postman_collection.json")
with open(out, "w", encoding="utf-8") as f:
    json.dump(collection, f, ensure_ascii=False, indent=2)
n = sum(len(f["item"]) for f in collection["item"])
print(out, n, "ca kiểm thử")
