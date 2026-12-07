package com.marketplace.backend.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * One "Đặt hàng" press, identified by the Idempotency-Key the web / app sends with it. A double click, or the
 * app re-sending after a dropped connection, finds this row and gets the first answer back instead of a
 * second set of orders. Inserted in the checkout's own transaction, so a failed checkout leaves no row and
 * the buyer can simply try again. Rows older than a day are deleted (CheckoutIdempotencyService).
 */
@Entity
@Table(name = "checkout_request_keys",
        uniqueConstraints = @UniqueConstraint(name = "uk_checkout_request_key", columnNames = {"user_id", "idem_key"}),
        indexes = @Index(name = "idx_checkout_request_keys_created", columnList = "created_at"))
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CheckoutRequestKey {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "idem_key", nullable = false, length = 64)
    private String idemKey;

    // the checkout's JSON answer, replayed as is
    @Column(columnDefinition = "text")
    private String response;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
