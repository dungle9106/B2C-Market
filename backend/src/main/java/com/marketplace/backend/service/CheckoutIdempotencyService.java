package com.marketplace.backend.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketplace.backend.exception.ApiException;
import com.marketplace.backend.repository.CheckoutRequestKeyRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Idempotency-Key for "Đặt hàng" (CheckoutService.placeOrders): the same key from the same buyer always gets
 * the first checkout's answer and never creates orders twice. Both calls join the checkout's transaction, so
 * the key, the orders and the stored answer are committed - or rolled back - together.
 */
@Service
@RequiredArgsConstructor
public class CheckoutIdempotencyService {

    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9_-]{8,64}");

    private final CheckoutRequestKeyRepository repository;
    private final ObjectMapper objectMapper;

    /** Empty: go ahead and place the orders. Present: this key was already used, here is its answer. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Map<String, Object>> claimOrReplay(Long userId, String key) {
        if (!VALID.matcher(key).matches()) {
            throw new ApiException("Idempotency-Key không hợp lệ (8-64 ký tự chữ, số, '-' hoặc '_')", HttpStatus.BAD_REQUEST);
        }
        if (repository.claim(userId, key) == 1) return Optional.empty();
        String previous = repository.findByUserIdAndIdemKey(userId, key).map(k -> k.getResponse()).orElse(null);
        if (previous == null) {
            throw new ApiException("Đơn hàng đang được xử lý, vui lòng chờ trong giây lát", HttpStatus.CONFLICT);
        }
        try {
            return Optional.of(objectMapper.readValue(previous, new TypeReference<Map<String, Object>>() {}));
        } catch (Exception e) {
            throw new ApiException("Không đọc được kết quả đặt hàng trước đó", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void remember(Long userId, String key, Map<String, Object> answer) {
        try {
            repository.saveResponse(userId, key, objectMapper.writeValueAsString(answer));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("checkout answer is not serializable", e);
        }
    }

    // a retry comes within seconds or minutes; a day of keys is plenty
    @Scheduled(cron = "0 30 3 * * *")
    @Transactional
    public void deleteOldKeys() {
        repository.deleteOlderThan(LocalDateTime.now().minusDays(1));
    }
}
