package com.marketplace.backend.repository;

import com.marketplace.backend.entity.CheckoutRequestKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;

public interface CheckoutRequestKeyRepository extends JpaRepository<CheckoutRequestKey, Long> {

    /**
     * Claims the key: 1 = this request is the first, 0 = the key is already used. When another request
     * holding the same key is still running, PostgreSQL makes this wait until that one commits (then 0)
     * or rolls back (then 1), so two simultaneous presses can never both go through.
     */
    @Modifying
    @Query(value = "INSERT INTO checkout_request_keys (user_id, idem_key, created_at) VALUES (:userId, :key, now()) "
            + "ON CONFLICT (user_id, idem_key) DO NOTHING", nativeQuery = true)
    int claim(@Param("userId") Long userId, @Param("key") String key);

    Optional<CheckoutRequestKey> findByUserIdAndIdemKey(Long userId, String idemKey);

    @Modifying
    @Query("UPDATE CheckoutRequestKey k SET k.response = :response WHERE k.userId = :userId AND k.idemKey = :key")
    int saveResponse(@Param("userId") Long userId, @Param("key") String key, @Param("response") String response);

    @Modifying
    @Query("DELETE FROM CheckoutRequestKey k WHERE k.createdAt < :before")
    int deleteOlderThan(@Param("before") LocalDateTime before);
}
