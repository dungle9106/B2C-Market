package com.marketplace.backend.repository;

import com.marketplace.backend.entity.WalletTopUp;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface WalletTopUpRepository extends JpaRepository<WalletTopUp, Long> {

    Optional<WalletTopUp> findByTxnRef(String txnRef);

    // the return and the IPN can arrive together: one of them waits, then sees PAID
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM WalletTopUp t WHERE t.txnRef = :txnRef")
    Optional<WalletTopUp> lockByTxnRef(@Param("txnRef") String txnRef);

    long countByUserIdAndStatusAndCreatedAtAfter(Long userId, WalletTopUp.Status status, LocalDateTime after);

    List<WalletTopUp> findTop50ByStatusAndCreatedAtBeforeOrderByIdAsc(WalletTopUp.Status status, LocalDateTime before);
}
