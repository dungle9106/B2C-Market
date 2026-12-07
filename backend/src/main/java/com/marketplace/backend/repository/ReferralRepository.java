package com.marketplace.backend.repository;

import com.marketplace.backend.entity.Order;
import com.marketplace.backend.entity.OrderStatus;
import com.marketplace.backend.entity.Referral;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ReferralRepository extends JpaRepository<Referral, Long> {

    Optional<Referral> findByInviteeId(Long inviteeId);

    List<Referral> findByInviterIdOrderByIdDesc(Long inviterId);

    List<Referral> findTop200ByStatusOrderByIdAsc(Referral.Status status);

    long countByInviterIdAndStatus(Long inviterId, Referral.Status status);

    // the invited buyer's delivered orders past the return window, oldest first
    @Query("SELECT o FROM Order o WHERE o.buyer.id = :buyerId AND o.status = :delivered AND o.deliveredAt < :cutoff ORDER BY o.deliveredAt ASC")
    List<Order> completedOrders(@Param("buyerId") Long buyerId, @Param("delivered") OrderStatus delivered, @Param("cutoff") LocalDateTime cutoff);
}
