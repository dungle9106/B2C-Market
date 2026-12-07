package com.marketplace.backend.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * "Mời bạn bè": a buyer who signed up with a friend's code. Both get Shoppi Xu once the new buyer's first order is
 * completed (delivered, past the return window, no open return): a real purchase, not just an account.
 * One row per invited account (unique invitee).
 */
@Entity
@Table(name = "referrals",
        uniqueConstraints = @UniqueConstraint(name = "uk_referral_invitee", columnNames = "invitee_id"),
        indexes = {@Index(name = "idx_referral_inviter", columnList = "inviter_id"), @Index(name = "idx_referral_status", columnList = "status")})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Referral {

    public enum Status { PENDING, REWARDED, REJECTED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "inviter_id", nullable = false)
    private Long inviterId;

    @Column(name = "invitee_id", nullable = false)
    private Long inviteeId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private Status status = Status.PENDING;

    // why it was not rewarded (same phone as the inviter, limit reached...)
    @Column(length = 200)
    private String reason;

    private long inviterCoins;
    private long inviteeCoins;

    // the completed order that unlocked the reward
    @Column(length = 40)
    private String orderCode;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    private LocalDateTime rewardedAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) createdAt = LocalDateTime.now();
    }
}
