package com.marketplace.backend.service;

import com.marketplace.backend.entity.Order;
import com.marketplace.backend.entity.OrderStatus;
import com.marketplace.backend.entity.Product;
import com.marketplace.backend.entity.ProductVariant;
import com.marketplace.backend.entity.Shop;
import com.marketplace.backend.entity.Voucher;
import com.marketplace.backend.entity.VoucherType;
import com.marketplace.backend.repository.VoucherRepository;
import com.marketplace.backend.util.TextNormalizer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

// "Goi y tra loi" for the seller (product question or a buyer's chat message).
// The draft is built only from the shop's real data (stock, variants, price, vouchers, policies):
// with an LLM configured it is phrased by the model, otherwise assembled from rules.
// The seller always reviews it before sending.
@Service
@RequiredArgsConstructor
public class ReplySuggestService {

    private final AIService aiService;
    private final VoucherRepository voucherRepository;

    /** { answer, source: "ai" | "rule" } */
    public Map<String, String> suggest(String question, Product product, Shop shop, String customerName) {
        return suggest(question, product, shop, customerName, null, List.of());
    }

    /** A chat: also the buyer's order with this shop and the last messages of the thread (oldest first). */
    public Map<String, String> suggest(String question, Product product, Shop shop, String customerName, Order order, List<String> history) {
        List<String> facts = facts(product, shop);
        if (order != null) facts.add(orderFact(order));
        if (aiService.isConfigured()) {
            String system = "Bạn là nhân viên chăm sóc khách hàng của shop \"" + shop.getName() + "\" trên sàn thương mại điện tử. "
                    + "Trả lời câu hỏi của khách bằng tiếng Việt, lịch sự, ngắn gọn (tối đa 60 từ), xưng \"shop\" và gọi khách là \"bạn\". "
                    + "Chỉ dùng các thông tin được cung cấp, không bịa thêm. Nếu thiếu thông tin, mời khách nhắn tin để shop kiểm tra. "
                    + "Chỉ trả về câu trả lời.";
            String user = "Thông tin:\n- " + String.join("\n- ", facts)
                    + (history == null || history.size() <= 1 ? "" : "\n\nĐoạn chat gần đây:\n" + String.join("\n", history))
                    + "\n\nCâu hỏi của khách: " + question;
            String answer = aiService.complete(system, user);
            // the provider answers with an apology text when the call fails: fall back to the rules then
            if (answer != null && !answer.isBlank() && !answer.startsWith("[AI") && !answer.startsWith("Xin lỗi, trợ lý AI")) {
                return Map.of("answer", answer.trim(), "source", "ai");
            }
        }
        return Map.of("answer", rules(question, product, shop, customerName, order), "source", "rule");
    }

    // ==================== the shop's AI assistant (answers the buyer itself) ====================

    /** What the assistant says, or handOff: a person from the shop has to answer. */
    public record AutoAnswer(String text, boolean handOff, String source) {}

    static final String HAND_OFF = "[CHUYEN_NGUOI_BAN]";

    /**
     * The assistant's own answer in a chat (no seller review): only the shop's real data, and it hands over to the
     * seller for what it can't settle (complaints, refunds, deals, anything not in the data). Without an LLM the
     * rules answer what they recognise; the rest goes to the seller.
     */
    public AutoAnswer autoAnswer(String question, Product product, Shop shop, String customerName, Order order, List<String> history) {
        return autoAnswer(question, product, shop, customerName, order, history, List.of());
    }

    /** candidates: when the buyer named no product, the shop's products the question may be about (name, price, stock). */
    public AutoAnswer autoAnswer(String question, Product product, Shop shop, String customerName, Order order, List<String> history,
                                 List<Product> candidates) {
        if (aiService.isConfigured()) {
            List<String> facts = facts(product, shop);
            if (product == null && candidates != null && !candidates.isEmpty())
                facts.add("Khách chưa gửi kèm sản phẩm. Sản phẩm của shop có thể liên quan: " + candidates.stream()
                        .map(c -> c.getName() + " (giá " + vnd(c.getEffectivePrice()) + ", " + (c.getStock() == null || c.getStock() <= 0 ? "hết hàng" : "còn " + c.getStock()) + ")")
                        .collect(Collectors.joining("; ")) + ". Nếu không rõ khách hỏi sản phẩm nào, hỏi lại khách hoặc mời khách gửi sản phẩm");
            if (order != null) facts.add(orderFact(order));
            String system = "Bạn là trợ lý AI trả lời tin nhắn thay cho shop \"" + shop.getName() + "\" trên sàn thương mại điện tử Shoppi. "
                    + "Trả lời khách bằng tiếng Việt, thân thiện, ngắn gọn (tối đa 70 từ), xưng \"mình\" và gọi khách là \"bạn\". "
                    + "CHỈ dùng thông tin được cung cấp, tuyệt đối không bịa giá, tồn kho, thời gian giao hay khuyến mãi; không hứa điều shop chưa ghi. "
                    + "Nếu câu hỏi cần người bán quyết định (khiếu nại, hàng lỗi, hoàn tiền, xin giảm giá riêng, đặt số lượng lớn, đổi địa chỉ đơn đã gửi) "
                    + "hoặc thông tin không có ở dưới, chỉ trả lời đúng chuỗi " + HAND_OFF + ". "
                    + "Chỉ trả về câu trả lời."
                    + (shop.getChatAiNote() != null && !shop.getChatAiNote().isBlank() ? "\nLưu ý của shop: " + shop.getChatAiNote().trim() : "");
            String user = "Thông tin:\n- " + String.join("\n- ", facts)
                    + (history == null || history.size() <= 1 ? "" : "\n\nĐoạn chat gần đây:\n" + String.join("\n", history))
                    + "\n\nTin nhắn mới của khách: " + question;
            String answer = aiService.complete(system, user);
            if (answer != null && !answer.isBlank() && !answer.startsWith("[AI") && !answer.startsWith("Xin lỗi, trợ lý AI")) {
                answer = answer.trim();
                return answer.contains(HAND_OFF) ? new AutoAnswer(null, true, "ai") : new AutoAnswer(answer, false, "ai");
            }
        }
        // without the model: complaints and requests only a person can grant go straight to the seller
        if (needsPerson(question)) return new AutoAnswer(null, true, "rule");
        String rule = rulesOrNull(question, product, shop, customerName, order);
        return rule == null ? new AutoAnswer(null, true, "rule") : new AutoAnswer(rule, false, "rule");
    }

    static boolean needsPerson(String question) {
        String q = " " + TextNormalizer.normalize(question == null ? "" : question).replaceAll("[^a-z0-9]+", " ").trim() + " ";
        return has(q, "khieu nai", "bi loi", "hang loi", "loi roi", "bi hu", "hu roi", "hong roi", "bi hong", "bi be", "bi vo", "bi nut", "hang gia", "khong giong",
                "sai hang", "giao sai", "thieu hang", "hoan tien", "tra lai tien", "boi thuong", "lua dao", "te qua", "that vong", "buc minh",
                "bao cao", "to cao", "giam rieng", "bot cho", "si so luong lon", "dat so luong lon");
    }

    // ==================== rule-based draft ====================

    String rules(String question, Product product, Shop shop, String customerName) {
        return rules(question, product, shop, customerName, null);
    }

    String rules(String question, Product product, Shop shop, String customerName, Order order) {
        String answer = rulesOrNull(question, product, shop, customerName, order);
        if (answer != null) return answer;
        String name = product != null ? product.getName() : "sản phẩm";
        return "Dạ " + (customerName == null || customerName.isBlank() ? "bạn" : customerName.trim()) + " ơi, "
                + "cảm ơn bạn đã quan tâm " + name + ". Shop đã nhận được câu hỏi và sẽ kiểm tra giúp bạn ngay, "
                + "bạn cần hỗ trợ thêm cứ nhắn tin cho shop nhé!";
    }

    /** The rule-based answer, or null when no rule recognises the question (the AI assistant then hands over). */
    String rulesOrNull(String question, Product product, Shop shop, String customerName, Order order) {
        // accent-free words separated by single spaces, so keys match whole words ("khong" must not match "hong")
        String q = " " + TextNormalizer.normalize(question == null ? "" : question).replaceAll("[^a-z0-9]+", " ").trim() + " ";
        List<String> parts = new ArrayList<>();
        String name = product != null ? product.getName() : "sản phẩm";

        boolean aboutOrder = has(q, "don hang", "don cua", "don em", "don minh", "don toi", "ma don", "van don", "ma van don", "kiem tra don",
                "dat roi", "da dat", "bao gio giao", "khi nao giao", "bao gio nhan", "khi nao nhan", "toi dau", "den dau", "o dau roi",
                "chua nhan", "chua giao", "chua thay", "huy don", "huy giup", "giao chua", "gui chua", "gui hang chua", "dong goi chua");
        if (aboutOrder) {
            parts.add(order == null ? "Bạn gửi giúp shop mã đơn hàng để shop kiểm tra ngay nhé" : orderAnswer(order, q));
        }
        if (has(q, "con hang", "het hang", "con khong", "con ko", "con k", "con size", "con mau", "co san", "con nhieu")) {
            if (product == null) parts.add("Bạn gửi giúp shop sản phẩm bạn quan tâm để shop kiểm tra tồn kho nhé");
            else if (product.getStock() == null || product.getStock() <= 0) parts.add(name + " hiện đang tạm hết hàng, shop sẽ sớm nhập thêm ạ");
            else {
                String inStock = variantsInStock(product);
                parts.add(name + " hiện vẫn còn hàng" + (inStock.isEmpty() ? " (" + product.getStock() + " sản phẩm)" : ", các phân loại còn: " + inStock));
            }
        }
        // "phân loại / màu nào": list the options; only a fit question (size, mặc vừa, cân nặng...) asks for the buyer's measurements
        boolean fit = has(q, "size", "kich co", "mac vua", "mac co vua", "can nang", "chieu cao", "form", "so do", "deo vua", "di vua");
        boolean options = has(q, "phan loai", "loai nao", "loai gi", "may loai", "bao nhieu loai", "mau nao", "mau gi", "co mau", "may mau",
                "kich thuoc", "mau sac", "lua chon", "option");
        if (fit || options) {
            String list = product == null ? "" : product.getVariants().stream().map(ProductVariant::getName).distinct()
                    .collect(Collectors.joining(", "));
            if (product == null) parts.add("Bạn gửi giúp shop sản phẩm bạn quan tâm để shop báo các phân loại nhé");
            else if (list.isEmpty()) parts.add(name + " chỉ có một loại như trong ảnh và mô tả sản phẩm");
            else {
                String inStock = variantsInStock(product);
                parts.add(name + " có các phân loại: " + list + (inStock.isEmpty() || inStock.equals(list) ? "" : " (còn hàng: " + inStock + ")"));
            }
            if (fit && product != null && !list.isEmpty()) parts.add("Bạn cho shop xin chiều cao, cân nặng hoặc kích thước bạn cần để shop tư vấn phân loại vừa nhất nhé");
        }
        if (has(q, "gia", "giam", "sale", "voucher", "ma giam", "khuyen mai", "mua nhieu", "re hon", "bot", "bao nhieu tien", "gia si", "si")) {
            if (product != null) parts.add("Giá hiện tại của " + name + " là " + vnd(product.getEffectivePrice()));
            if (product != null && !product.getWholesaleTiers().isEmpty() && !product.isFlashSaleActive()) parts.add("Mua nhiều giá tốt hơn: "
                    + product.getWholesaleTiers().stream().map(t -> "từ " + t.getMinQty() + " sản phẩm " + vnd(t.getPrice())).collect(Collectors.joining(", ")));
            String vouchers = vouchers(shop);
            parts.add(vouchers.isEmpty() ? "Bạn theo dõi shop để nhận mã giảm giá trong các chương trình sắp tới nhé"
                    : "Shop đang có mã giảm giá " + vouchers + ", bạn lưu mã và áp dụng khi thanh toán nhé");
        }
        if (!aboutOrder && has(q, "giao", "ship", "van chuyen", "bao lau", "may ngay", "nhan hang", "freeship", "phi van chuyen", "phi ship")) {
            String s = "Shop chuẩn bị hàng trong " + (shop.getHandlingDays() == null ? 1 : shop.getHandlingDays()) + " ngày"
                    + (shop.getProvince() != null ? " và gửi từ " + shop.getProvince() : "")
                    + ", thời gian giao tùy khu vực của bạn (hiển thị ở bước thanh toán)";
            if (product != null && product.isPreOrder()) s = "Đây là hàng đặt trước, shop cần " + product.getPreOrderDays()
                    + " ngày chuẩn bị" + (shop.getProvince() != null ? " rồi gửi từ " + shop.getProvince() : "") + ", thời gian giao tùy khu vực của bạn";
            if (product != null && product.isFreeShipping()) s += ". Sản phẩm được miễn phí vận chuyển";
            else if (shop.getFreeShipMinOrder() != null) s += ". Đơn từ " + vnd(shop.getFreeShipMinOrder()) + " được miễn phí vận chuyển";
            parts.add(s);
        }
        if (has(q, "doi tra", "doi hang", "doi size", "doi mau", "duoc doi", "tra hang", "hoan tien", "bao hanh", "bi loi", "hang loi",
                "bi hong", "hu hong", "bi rach")) {
            int days = product != null && product.getReturnDays() != null ? product.getReturnDays()
                    : shop.getDefaultReturnDays() == null ? 7 : shop.getDefaultReturnDays();
            parts.add(days > 0 ? "Sản phẩm được hỗ trợ đổi trả trong " + days + " ngày kể từ khi nhận hàng"
                    + (shop.getReturnConditions() != null ? " (" + shop.getReturnConditions().trim() + ")" : "")
                    : "Sản phẩm này không áp dụng đổi trả, bạn kiểm tra kỹ thông tin trước khi đặt giúp shop nhé");
        }
        if (has(q, "chat lieu", "chat vai", "loai vai", "vai gi", "chat luong", "lam bang", "xuat xu", "hang that", "chinh hang")) {
            String desc = product == null ? null : product.getDescription();
            parts.add(desc == null || desc.isBlank() ? "Thông tin chi tiết shop ghi trong phần mô tả sản phẩm"
                    : "Theo mô tả sản phẩm: \"" + firstSentence(desc) + "\"");
        }
        String greeting = "Dạ " + (customerName == null || customerName.isBlank() ? "bạn" : customerName.trim()) + " ơi, ";
        if (parts.isEmpty()) return null;
        String body = String.join(". ", parts);
        // "Dạ bạn ơi, giá hiện tại..." but keep a product name as written
        if (!body.startsWith(name)) body = lowerFirst(body);
        return greeting + body + ". Bạn cần hỗ trợ thêm cứ nhắn tin cho shop nhé!";
    }

    // facts given to the LLM: the same data the rules use
    private List<String> facts(Product p, Shop shop) {
        List<String> f = new ArrayList<>();
        if (p != null) {
            f.add("Sản phẩm: " + p.getName() + ", giá " + vnd(p.getEffectivePrice()) + ", tồn kho " + p.getStock());
            String inStock = variantsInStock(p);
            if (!inStock.isEmpty()) f.add("Phân loại còn hàng: " + inStock);
            if (p.getDescription() != null) f.add("Mô tả: " + cut(p.getDescription(), 600));
            f.add("Đổi trả: " + (p.getReturnDays() == null || p.getReturnDays() == 0 ? "không áp dụng" : p.getReturnDays() + " ngày"));
            if (p.isFreeShipping()) f.add("Miễn phí vận chuyển");
        }
        if (p != null && !p.getWholesaleTiers().isEmpty()) f.add("Giá sỉ: " + p.getWholesaleTiers().stream()
                .map(t -> "từ " + t.getMinQty() + " sp giá " + vnd(t.getPrice())).collect(Collectors.joining(", ")));
        if (p != null && p.isPreOrder()) f.add("Hàng đặt trước: shop cần " + p.getPreOrderDays() + " ngày chuẩn bị");
        f.add("Shop chuẩn bị hàng trong " + shop.getHandlingDays() + " ngày, gửi từ " + shop.getProvince());
        if (shop.getReturnConditions() != null) f.add("Điều kiện đổi trả: " + shop.getReturnConditions());
        String v = vouchers(shop);
        if (!v.isEmpty()) f.add("Mã giảm giá đang chạy: " + v);
        return f;
    }

    private static final java.time.format.DateTimeFormatter DAY = java.time.format.DateTimeFormatter.ofPattern("dd/MM");

    static String statusText(OrderStatus s) {
        return switch (s) {
            case AWAITING_PAYMENT -> "đang chờ thanh toán";
            case PENDING -> "đang chờ shop xác nhận";
            case CONFIRMED -> "đã được xác nhận, shop đang chuẩn bị hàng";
            case SHIPPING -> "đang được giao";
            case DELIVERED -> "đã giao thành công";
            case CANCELLED -> "đã bị hủy";
            default -> "đang ở trạng thái " + s.name();
        };
    }

    private static String eta(Order o) {
        if (o.getEstimatedDeliveryFrom() == null) return "";
        return o.getEstimatedDeliveryTo() == null || o.getEstimatedDeliveryTo().equals(o.getEstimatedDeliveryFrom())
                ? o.getEstimatedDeliveryFrom().format(DAY)
                : o.getEstimatedDeliveryFrom().format(DAY) + " - " + o.getEstimatedDeliveryTo().format(DAY);
    }

    static String orderFact(Order o) {
        String f = "Đơn gần nhất của khách: " + o.getCode() + ", " + statusText(o.getStatus());
        if (o.getTrackingNumber() != null) f += ", mã vận đơn " + o.getTrackingNumber() + (o.getCarrier() != null ? " (" + o.getCarrier() + ")" : "");
        if (!eta(o).isEmpty() && o.getStatus() != OrderStatus.DELIVERED && o.getStatus() != OrderStatus.CANCELLED) f += ", dự kiến giao " + eta(o);
        if (o.getDeliveredAt() != null) f += ", giao ngày " + o.getDeliveredAt().format(DAY);
        return f;
    }

    static String orderAnswer(Order o, String q) {
        StringBuilder sb = new StringBuilder("Đơn " + o.getCode() + " của bạn " + statusText(o.getStatus()));
        switch (o.getStatus()) {
            case SHIPPING -> {
                if (o.getTrackingNumber() != null) sb.append(", mã vận đơn ").append(o.getTrackingNumber())
                        .append(o.getCarrier() != null ? " (" + o.getCarrier() + ")" : "");
                if (!eta(o).isEmpty()) sb.append(", dự kiến giao ").append(eta(o));
                sb.append(". Bạn xem hành trình chi tiết trong mục Đơn mua nhé");
            }
            case PENDING, CONFIRMED -> {
                if (!eta(o).isEmpty()) sb.append(", dự kiến giao ").append(eta(o));
                if (has(q, "huy don", "huy giup")) sb.append(". Bạn có thể bấm Hủy đơn trong mục Đơn mua khi đơn chưa được giao cho đơn vị vận chuyển");
                else sb.append(". Shop sẽ gửi hàng sớm nhất cho bạn");
            }
            case DELIVERED -> sb.append(o.getDeliveredAt() != null ? " ngày " + o.getDeliveredAt().format(DAY) : "")
                    .append(". Nếu chưa nhận được hàng hoặc có vấn đề, bạn báo shop để shop kiểm tra với đơn vị vận chuyển nhé");
            case CANCELLED -> sb.append(o.getCancelReason() != null ? " (" + o.getCancelReason() + ")" : "")
                    .append(". Bạn có thể đặt lại, shop luôn sẵn sàng hỗ trợ");
            default -> { }
        }
        return sb.toString();
    }

    private String vouchers(Shop shop) {
        List<Voucher> list = voucherRepository.runningPublicOfShop(shop.getId(), LocalDateTime.now());
        return list.stream().limit(2).map(v -> v.getCode() + " (" + voucherText(v) + ")").collect(Collectors.joining(", "));
    }

    private static String voucherText(Voucher v) {
        String value = v.getType() == VoucherType.PERCENT ? "giảm " + v.getDiscountValue().stripTrailingZeros().toPlainString() + "%"
                : v.getType() == VoucherType.SHIPPING ? "giảm " + vnd(v.getDiscountValue()) + " phí vận chuyển"
                : "giảm " + vnd(v.getDiscountValue());
        return v.getMinOrderAmount() != null && v.getMinOrderAmount().signum() > 0
                ? value + " cho đơn từ " + vnd(v.getMinOrderAmount()) : value;
    }

    private static String variantsInStock(Product p) {
        return p.getVariants().stream().filter(v -> v.getStock() != null && v.getStock() > 0)
                .map(ProductVariant::getName).collect(Collectors.joining(", "));
    }

    private static boolean has(String words, String... keys) {
        for (String k : keys) if (words.contains(" " + k + " ")) return true;
        return false;
    }

    private static String firstSentence(String s) {
        String t = s.replaceAll("\\s+", " ").trim();
        int dot = t.indexOf(". ");
        return cut(dot > 20 ? t.substring(0, dot) : t, 160);
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3).trim() + "...";
    }

    private static String lowerFirst(String s) {
        return s.isEmpty() ? s : Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    static String vnd(BigDecimal v) {
        return "₫" + NumberFormat.getInstance(Locale.forLanguageTag("vi-VN")).format(v == null ? 0 : v.setScale(0, java.math.RoundingMode.HALF_UP));
    }
}
