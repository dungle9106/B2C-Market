package com.marketplace.backend.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * One top-up of the ShoppiPay wallet through VNPay. The money is only added to the wallet when VNPay confirms it
 * (signed return or IPN, amount checked), once: the row is locked while confirming and PAID is final.
 */
@Entity
@Table(name = "wallet_top_ups",
        uniqueConstraints = @UniqueConstraint(name = "uk_wallet_top_up_ref", columnNames = "txn_ref"),
        indexes = {@Index(name = "idx_wallet_top_up_user", columnList = "user_id, id"),
                   @Index(name = "idx_wallet_top_up_status", columnList = "status, created_at")})
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WalletTopUp {

    public enum Status { PENDING, PAID, FAILED, EXPIRED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, precision = 14, scale = 2)
    private BigDecimal amount;

    @Column(name = "txn_ref", nullable = false, length = 40)
    private String txnRef;   // vnp_TxnRef: "NAP" + time + random

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private Status status;

    @Column(length = 40)
    private String gatewayTransactionNo;   // vnp_TransactionNo

    @Column(length = 20)
    private String gatewayBankCode;

    @Column(length = 20)
    private String gatewayPayDate;          // yyyyMMddHHmmss (VNPay time), needed for a refund

    @Column(length = 160)
    private String gatewayMessage;          // VNPay's answer when it failed ("Bạn đã hủy giao dịch"...)

    @Column(updatable = false)
    private LocalDateTime createdAt;

    private LocalDateTime paidAt;

    @PrePersist
    public void prePersist() {
        if (createdAt == null) createdAt = LocalDateTime.now();
        if (status == null) status = Status.PENDING;
    }
}
