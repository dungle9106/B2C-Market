package com.marketplace.backend.service;

import com.marketplace.backend.entity.*;
import com.marketplace.backend.exception.ApiException;
import com.marketplace.backend.repository.ReferralRepository;
import com.marketplace.backend.repository.ReturnRequestRepository;
import com.marketplace.backend.repository.UserRepository;
import com.marketplace.backend.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.*;

/**
 * "Mời bạn bè nhận Xu". Every buyer has a code to share; a new account created with it is linked to the inviter.
 * The reward waits for a real purchase: when the new buyer's first order is completed (delivered, past the return
 * window, no open return), the inviter and the friend both receive Shoppi Xu. Checked once an hour.
 * Guards: not one's own code, not the inviter's phone number, at most maxRewards paid invitations per inviter,
 * an invitation with no completed order in 90 days lapses.
 */
@Slf4j
@Service
@Transactional(noRollbackFor = ApiException.class)
@RequiredArgsConstructor
public class ReferralService {

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";   // no 0/O, 1/I
    private static final Set<ReturnStatus> OPEN_RETURN = EnumSet.of(ReturnStatus.REQUESTED, ReturnStatus.ESCALATED);
    private static final int LAPSE_DAYS = 90;

    private final ReferralRepository referralRepository;
    private final UserRepository userRepository;
    private final ReturnRequestRepository returnRepository;
    private final CoinService coinService;
    private final NotificationService notificationService;
    private final PlatformConfig config;
    private final SecureRandom random = new SecureRandom();

    @Value("${app.referral.inviter-coins:20000}")
    private long inviterCoins;
    @Value("${app.referral.invitee-coins:10000}")
    private long inviteeCoins;
    @Value("${app.referral.max-rewards:50}")
    private int maxRewards;
    @Value("${app.frontend-url:http://localhost:5173}")
    private String frontendUrl;

    // ==================== buyer ====================

    /** The buyer's code and link, the rewards, and the friends invited so far. */
    public Map<String, Object> mine() {
        User me = userRepository.findById(CurrentUser.id()).orElseThrow();
        String code = codeOf(me);
        List<Referral> list = referralRepository.findByInviterIdOrderByIdDesc(me.getId());
        Map<Long, User> friends = new HashMap<>();
        userRepository.findAllById(list.stream().map(Referral::getInviteeId).toList()).forEach(u -> friends.put(u.getId(), u));
        List<Map<String, Object>> rows = new ArrayList<>();
        long earned = 0;
        for (Referral r : list) {
            User f = friends.get(r.getInviteeId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("friend", f == null ? "Người dùng Shoppi" : mask(f.getFullName()));
            m.put("joinedAt", r.getCreatedAt());
            m.put("status", r.getStatus().name());
            m.put("reason", r.getReason());
            m.put("coins", r.getInviterCoins());
            m.put("rewardedAt", r.getRewardedAt());
            rows.add(m);
            earned += r.getInviterCoins();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("link", frontendUrl.replaceAll("/$", "") + "/register?ref=" + code);
        m.put("inviterCoins", inviterCoins);
        m.put("inviteeCoins", inviteeCoins);
        m.put("maxRewards", maxRewards);
        m.put("holdDays", config.settlementHoldDays());
        m.put("invited", list.size());
        m.put("rewarded", list.stream().filter(r -> r.getStatus() == Referral.Status.REWARDED).count());
        m.put("coinsEarned", earned);
        m.put("friends", rows);
        return m;
    }

    /** Public, for the sign-up page: who invites ("Bạn được Minh A. mời"), or an error for an unknown code. */
    @Transactional(readOnly = true, noRollbackFor = ApiException.class)
    public Map<String, Object> lookup(String code) {
        User inviter = inviterFor(code);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", inviter.getReferralCode());
        m.put("inviter", mask(inviter.getFullName()));
        m.put("inviteeCoins", inviteeCoins);
        return m;
    }

    /** At sign-up (AuthService): links the new account to the inviter. A wrong code stops the sign-up with a message. */
    public void attach(User invitee, String code) {
        if (code == null || code.isBlank()) return;
        User inviter = inviterFor(code);
        if (inviter.getId().equals(invitee.getId())) throw bad("Không thể dùng mã mời của chính bạn");
        if (referralRepository.findByInviteeId(invitee.getId()).isPresent()) return;
        referralRepository.save(Referral.builder().inviterId(inviter.getId()).inviteeId(invitee.getId()).build());
        notificationService.notify(inviter.getId(), NotificationType.PROMOTION, "Bạn bè đã nhận lời mời của bạn",
                invitee.getFullName() + " vừa tham gia Shoppi bằng mã của bạn. Khi bạn ấy hoàn tất đơn hàng đầu tiên, "
                        + "bạn nhận " + inviterCoins + " Xu.", "/account/referrals");
    }

    private User inviterFor(String code) {
        String c = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        return userRepository.findByReferralCode(c).filter(User::isEnabled)
                .orElseThrow(() -> bad("Mã mời không tồn tại hoặc đã hết hiệu lực"));
    }

    private String codeOf(User user) {
        if (user.getReferralCode() != null) return user.getReferralCode();
        for (int attempt = 0; attempt < 20; attempt++) {
            StringBuilder sb = new StringBuilder("SP");
            for (int i = 0; i < 6; i++) sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
            if (userRepository.findByReferralCode(sb.toString()).isEmpty()) {
                user.setReferralCode(sb.toString());
                userRepository.save(user);
                return user.getReferralCode();
            }
        }
        throw new IllegalStateException("could not make a referral code");
    }

    // "Nguyễn Minh Anh" -> "Nguyễn M*** A**": recognisable by a friend, not a full name for strangers
    static String mask(String name) {
        if (name == null || name.isBlank()) return "Người dùng Shoppi";
        String[] w = name.trim().split("\\s+");
        StringBuilder sb = new StringBuilder(w[0]);
        for (int i = 1; i < w.length; i++) sb.append(' ').append(w[i].charAt(0)).append("*".repeat(Math.max(1, w[i].length() - 1)));
        return sb.toString();
    }

    // ==================== rewards ====================

    @Scheduled(fixedDelay = 60 * 60_000, initialDelay = 180_000)
    public void rewardCompleted() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime cutoff = now.minusDays(config.settlementHoldDays());
        for (Referral r : referralRepository.findTop200ByStatusOrderByIdAsc(Referral.Status.PENDING)) {
            try {
                check(r, now, cutoff);
            } catch (Exception e) {
                log.warn("Referral {} not checked: {}", r.getId(), e.getMessage());
            }
        }
    }

    void check(Referral r, LocalDateTime now, LocalDateTime cutoff) {
        User invitee = userRepository.findById(r.getInviteeId()).orElse(null);
        User inviter = userRepository.findById(r.getInviterId()).orElse(null);
        if (invitee == null || inviter == null || !invitee.isEnabled() || invitee.getDeletedAt() != null) {
            reject(r, "Tài khoản không còn hoạt động");
            return;
        }
        Order first = referralRepository.completedOrders(invitee.getId(), OrderStatus.DELIVERED, cutoff).stream()
                .filter(o -> !returnRepository.existsByOrderIdAndStatusIn(o.getId(), OPEN_RETURN)).findFirst().orElse(null);
        if (first == null) {
            if (r.getCreatedAt().isBefore(now.minusDays(LAPSE_DAYS))) reject(r, "Quá " + LAPSE_DAYS + " ngày chưa có đơn hàng hoàn tất");
            return;
        }
        String phone = digits(invitee.getPhone());
        if (!phone.isEmpty() && phone.equals(digits(inviter.getPhone()))) {
            reject(r, "Trùng số điện thoại với người mời");
            return;
        }
        boolean inviterPaid = referralRepository.countByInviterIdAndStatus(inviter.getId(), Referral.Status.REWARDED) < maxRewards;
        String ref = "RF" + r.getId();
        r.setStatus(Referral.Status.REWARDED);
        r.setRewardedAt(now);
        r.setOrderCode(first.getCode());
        r.setInviteeCoins(inviteeCoins);
        coinService.grant(invitee.getId(), inviteeCoins, CoinTransaction.Type.REFERRAL, ref, "Quà chào mừng bạn mới (mời bởi bạn bè)");
        notificationService.notify(invitee.getId(), NotificationType.PROMOTION, "Bạn nhận " + inviteeCoins + " Shoppi Xu",
                "Quà chào mừng vì bạn tham gia Shoppi qua lời mời của bạn bè và đã hoàn tất đơn hàng đầu tiên.", "/account/coins");
        if (inviterPaid) {
            r.setInviterCoins(inviterCoins);
            coinService.grant(inviter.getId(), inviterCoins, CoinTransaction.Type.REFERRAL, ref, "Thưởng mời bạn " + mask(invitee.getFullName()));
            notificationService.notify(inviter.getId(), NotificationType.PROMOTION, "Bạn nhận " + inviterCoins + " Shoppi Xu",
                    mask(invitee.getFullName()) + " đã hoàn tất đơn hàng đầu tiên. Cảm ơn bạn đã giới thiệu Shoppi!", "/account/referrals");
        } else {
            r.setReason("Đã đạt tối đa " + maxRewards + " lượt thưởng mời bạn");
        }
        referralRepository.save(r);
    }

    private void reject(Referral r, String reason) {
        r.setStatus(Referral.Status.REJECTED);
        r.setReason(reason);
        referralRepository.save(r);
    }

    private static String digits(String s) {
        return s == null ? "" : s.replaceAll("\\D", "");
    }

    private static ApiException bad(String m) {
        return new ApiException(m, HttpStatus.BAD_REQUEST);
    }
}
