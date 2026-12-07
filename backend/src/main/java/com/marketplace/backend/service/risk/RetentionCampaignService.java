package com.marketplace.backend.service.risk;

import com.marketplace.backend.entity.*;
import com.marketplace.backend.repository.RetentionActionRepository;
import com.marketplace.backend.repository.SavedVoucherRepository;
import com.marketplace.backend.repository.UserRepository;
import com.marketplace.backend.repository.VoucherRepository;
import com.marketplace.backend.service.NotificationService;
import com.marketplace.backend.service.reco.RecommendationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.*;

/**
 * "Voucher giữ chân cá nhân hóa", automatic: every week the buyers the churn model rates HIGH get a private voucher
 * sized for them, and a random HOLDOUT share gets nothing, so the real effect can be measured:
 *
 *   uplift = (buyers who ordered again within 30 days, among those who got the voucher)
 *          - (the same rate in the holdout group)
 *
 * The offer: a bigger discount for a higher risk and for buyers who spent more; the cap and the minimum order follow
 * the buyer's own average order, so a 50k shopper is not asked for 500k. The notification names a product the
 * recommendation model picks for them. Buyers who got any win-back in the last 30 days are left alone.
 */
@Slf4j
@Service
public class RetentionCampaignService {

    static final String SENT = "AUTO_WINBACK";
    static final String HOLDOUT = "HOLDOUT";
    static final int OFFER_DAYS = 14;

    private final ChurnService churnService;
    private final NamedParameterJdbcTemplate jdbc;
    private final VoucherRepository voucherRepository;
    private final SavedVoucherRepository savedVoucherRepository;
    private final UserRepository userRepository;
    private final RetentionActionRepository actionRepository;
    private final NotificationService notificationService;
    private final RecommendationService recommendationService;
    private final TransactionTemplate tx;
    private final Random random = new SecureRandom();

    @Value("${app.retention.auto-winback:true}")
    private boolean enabled;
    @Value("${app.retention.holdout-percent:20}")
    private int holdoutPercent;
    @Value("${app.retention.max-per-run:200}")
    private int maxPerRun;

    private volatile Map<String, Object> lastRun;

    public RetentionCampaignService(ChurnService churnService, NamedParameterJdbcTemplate jdbc, VoucherRepository voucherRepository,
                                    SavedVoucherRepository savedVoucherRepository, UserRepository userRepository,
                                    RetentionActionRepository actionRepository, NotificationService notificationService,
                                    RecommendationService recommendationService, PlatformTransactionManager txManager) {
        this.churnService = churnService;
        this.jdbc = jdbc;
        this.voucherRepository = voucherRepository;
        this.savedVoucherRepository = savedVoucherRepository;
        this.userRepository = userRepository;
        this.actionRepository = actionRepository;
        this.notificationService = notificationService;
        this.recommendationService = recommendationService;
        this.tx = new TransactionTemplate(txManager);
    }

    /** The offer for one buyer: percent off, cap and minimum order (VND). */
    record Offer(int percent, long maxDiscount, long minOrder) { }

    static Offer offerFor(double probability, double spend, int orders) {
        double aov = spend / Math.max(1, orders);
        int percent = probability >= 0.8 ? 20 : probability >= 0.6 ? 15 : 10;
        if (spend >= 2_000_000) percent += 5;   // valuable buyers: worth a bit more
        // round numbers: easier to read, and buyers with similar baskets share one voucher code
        long cap = Math.max(20_000, Math.min(100_000, Math.round(aov * 0.3 / 10_000) * 10_000));
        long min = aov >= 100_000 ? Math.round(aov * 0.6 / 50_000) * 50_000 : 0;
        return new Offer(percent, cap, min);
    }

    @Scheduled(cron = "${app.retention.auto-cron:0 0 9 * * MON}")
    public void weekly() {
        if (!enabled) return;
        try {
            run(null);
        } catch (Exception e) {
            log.warn("Automatic win-back campaign failed: {}", e.getMessage());
        }
    }

    /** One campaign round; adminId = who pressed "Chạy ngay" (null = the weekly schedule). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> run(Long adminId) {
        List<Map<String, Object>> risky = (List<Map<String, Object>>) churnService.atRisk("HIGH", "value", 500).get("items");
        Set<Long> recent = new HashSet<>(jdbc.queryForList("""
                select distinct user_id from retention_actions where type in ('WINBACK_VOUCHER', 'AUTO_WINBACK', 'HOLDOUT')
                and created_at > now() - interval '30 days'""", Map.of(), Long.class));
        List<Map<String, Object>> targets = risky.stream().filter(m -> !recent.contains((Long) m.get("userId"))).limit(maxPerRun).toList();

        // vouchers grouped by identical terms: one private code per offer, each buyer gets it in their wallet
        Map<Offer, List<Map<String, Object>>> byOffer = new LinkedHashMap<>();
        List<Map<String, Object>> holdout = new ArrayList<>();
        for (Map<String, Object> m : targets) {
            if (random.nextInt(100) < holdoutPercent) holdout.add(m);
            else {
                double spend = m.get("spend") == null ? 0 : ((BigDecimal) m.get("spend")).doubleValue();
                byOffer.computeIfAbsent(offerFor((Double) m.get("probability"), spend, (Integer) m.get("orders")), k -> new ArrayList<>()).add(m);
            }
        }
        LocalDateTime now = LocalDateTime.now();
        int sent = tx.execute(st -> {
            int n = 0;
            for (Map<String, Object> m : holdout) {
                actionRepository.save(RetentionAction.builder().userId((Long) m.get("userId")).type(HOLDOUT)
                        .churnProbability((Double) m.get("probability")).spendBefore((BigDecimal) m.get("spend")).sentBy(adminId).createdAt(now).build());
            }
            for (Map.Entry<Offer, List<Map<String, Object>>> e : byOffer.entrySet()) {
                Offer o = e.getKey();
                Voucher v = voucherRepository.save(Voucher.builder().code(newCode()).scope(VoucherScope.PLATFORM).type(VoucherType.PERCENT)
                        .discountValue(BigDecimal.valueOf(o.percent())).maxDiscountAmount(BigDecimal.valueOf(o.maxDiscount()))
                        .minOrderAmount(o.minOrder() > 0 ? BigDecimal.valueOf(o.minOrder()) : null)
                        .usageLimit(e.getValue().size()).usedCount(0).perUserLimit(1).startAt(now).endAt(now.plusDays(OFFER_DAYS))
                        .active(true).publicVisible(false).build());
                for (Map<String, Object> m : e.getValue()) {
                    Long id = (Long) m.get("userId");
                    savedVoucherRepository.save(SavedVoucher.builder().user(userRepository.getReferenceById(id)).voucher(v).savedAt(now).build());
                    actionRepository.save(RetentionAction.builder().userId(id).type(SENT).voucherCode(v.getCode())
                            .churnProbability((Double) m.get("probability")).spendBefore((BigDecimal) m.get("spend")).sentBy(adminId).createdAt(now).build());
                    notificationService.notify(id, NotificationType.PROMOTION, "Ưu đãi riêng cho bạn: giảm " + o.percent() + "%", message(o, pick(id)),
                            "/account/vouchers");
                    n++;
                }
            }
            return n;
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("at", now);
        out.put("candidates", risky.size());
        out.put("skippedRecent", risky.stream().filter(m -> recent.contains((Long) m.get("userId"))).count());
        out.put("sent", sent);
        out.put("holdout", holdout.size());
        out.put("offers", byOffer.entrySet().stream().map(e -> Map.of("percent", e.getKey().percent(), "maxDiscount", e.getKey().maxDiscount(),
                "minOrder", e.getKey().minOrder(), "buyers", e.getValue().size())).toList());
        out.put("auto", adminId == null);
        lastRun = out;
        log.info("Win-back campaign: {} vouchers sent, {} in holdout", sent, holdout.size());
        return out;
    }

    private String newCode() {
        String code;
        do {
            code = "RIENG" + (100000 + random.nextInt(900000));
        } while (voucherRepository.existsByCodeIgnoreCase(code));
        return code;
    }

    /** a product the recommendation model picks for this buyer, or null */
    private String pick(Long userId) {
        try {
            return recommendationService.forUser(userId).stream().findFirst().map(p -> p.getName()).orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    static String message(Offer o, String product) {
        String money = String.format(Locale.ROOT, "%,d", o.maxDiscount()).replace(',', '.') + "đ";
        String text = "Shoppi gửi bạn mã giảm " + o.percent() + "% (tối đa " + money + ")"
                + (o.minOrder() > 0 ? " cho đơn từ " + String.format(Locale.ROOT, "%,d", o.minOrder()).replace(',', '.') + "đ" : "")
                + ", đã có trong ví voucher, hạn " + OFFER_DAYS + " ngày.";
        if (product != null) text += " Có thể bạn sẽ thích: " + (product.length() > 50 ? product.substring(0, 47) + "..." : product) + ".";
        return text;
    }

    /**
     * Was it worth it? Buyers who ordered again within 30 days, with and without the voucher. Only rounds at least
     * 30 days old count as finished; newer ones are shown as "đang theo dõi".
     */
    public Map<String, Object> status() {
        List<Map<String, Object>> groups = jdbc.queryForList("""
                select a.type, count(*) as buyers,
                  count(*) filter (where a.created_at <= now() - interval '30 days') as finished,
                  count(*) filter (where a.created_at <= now() - interval '30 days' and exists (select 1 from orders o where o.buyer_id = a.user_id
                      and o.status <> 'CANCELLED' and o.created_at > a.created_at and o.created_at < a.created_at + interval '30 days')) as returned,
                  count(*) filter (where exists (select 1 from orders o where o.buyer_id = a.user_id and o.status <> 'CANCELLED'
                      and o.created_at > a.created_at and o.created_at < a.created_at + interval '30 days')) as returned_so_far
                from retention_actions a where a.type in ('AUTO_WINBACK', 'HOLDOUT') group by a.type""", Map.of());
        Map<String, Map<String, Object>> by = new HashMap<>();
        groups.forEach(g -> by.put((String) g.get("type"), g));
        Double sentRate = rate(by.get(SENT)), holdRate = rate(by.get(HOLDOUT));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", enabled);
        out.put("holdoutPercent", holdoutPercent);
        out.put("maxPerRun", maxPerRun);
        out.put("offerDays", OFFER_DAYS);
        out.put("sent", group(by.get(SENT), sentRate));
        out.put("holdout", group(by.get(HOLDOUT), holdRate));
        out.put("uplift", sentRate != null && holdRate != null ? Math.round((sentRate - holdRate) * 1000) / 10.0 : null);
        out.put("used", jdbc.queryForObject("""
                select count(distinct o.id) from orders o join vouchers v on v.id = o.platform_voucher_id
                where v.code in (select voucher_code from retention_actions where type = 'AUTO_WINBACK')""", Map.of(), Long.class));
        out.put("lastRun", lastRun);
        return out;
    }

    private static Double rate(Map<String, Object> g) {
        if (g == null) return null;
        long finished = ((Number) g.get("finished")).longValue();
        return finished == 0 ? null : ((Number) g.get("returned")).doubleValue() / finished;
    }

    private static Map<String, Object> group(Map<String, Object> g, Double rate) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("buyers", g == null ? 0 : g.get("buyers"));
        m.put("finished", g == null ? 0 : g.get("finished"));
        m.put("returnedSoFar", g == null ? 0 : g.get("returned_so_far"));
        m.put("returnRate", rate == null ? null : Math.round(rate * 1000) / 10.0);
        return m;
    }
}
