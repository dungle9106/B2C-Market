package com.marketplace.backend.service;

import com.marketplace.backend.exception.ApiException;
import com.marketplace.backend.repository.CheckoutRequestKeyRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Idempotency-Key of "Đặt hàng" against a real PostgreSQL (it relies on INSERT ... ON CONFLICT waiting for the
 * other transaction). Same database and skip rule as StockConcurrencyTest.
 */
@DataJpaTest(showSql = false, properties = {
        "spring.datasource.url=${TEST_DATABASE_URL:jdbc:postgresql://localhost:5433/shoppi_test}",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.hikari.maximum-pool-size=20"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import(CheckoutIdempotencyService.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@EnabledIf("com.marketplace.backend.service.StockConcurrencyTest#databaseReachable")
class CheckoutIdempotencyTest {

    @Autowired CheckoutIdempotencyService idempotency;
    @Autowired CheckoutRequestKeyRepository repository;
    @Autowired PlatformTransactionManager txManager;

    private TransactionTemplate tx;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(txManager);
        repository.deleteAll();
    }

    private static Map<String, Object> answer(String code) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("checkoutCode", code);
        m.put("paymentRequired", false);
        m.put("orders", List.of(Map.of("code", code + "-1")));
        return m;
    }

    @Test
    void sameKeyReturnsTheFirstAnswer() {
        String key = UUID.randomUUID().toString();
        assertTrue(tx.execute(st -> idempotency.claimOrReplay(7L, key)).isEmpty(), "first press goes through");
        tx.executeWithoutResult(st -> idempotency.remember(7L, key, answer("CK1")));

        Optional<Map<String, Object>> again = tx.execute(st -> idempotency.claimOrReplay(7L, key));
        assertTrue(again.isPresent());
        assertEquals("CK1", again.get().get("checkoutCode"));
        assertEquals(1, repository.count());
    }

    @Test
    void keysBelongToOneBuyer() {
        String key = UUID.randomUUID().toString();
        assertTrue(tx.execute(st -> idempotency.claimOrReplay(1L, key)).isEmpty());
        assertTrue(tx.execute(st -> idempotency.claimOrReplay(2L, key)).isEmpty(), "another buyer's key never replays");
    }

    @Test
    void failedCheckoutFreesTheKey() {
        String key = UUID.randomUUID().toString();
        assertThrows(ApiException.class, () -> tx.executeWithoutResult(st -> {
            idempotency.claimOrReplay(7L, key);
            throw new ApiException("Sản phẩm vừa hết hàng", HttpStatus.BAD_REQUEST); // checkout fails: rolled back
        }));
        assertTrue(tx.execute(st -> idempotency.claimOrReplay(7L, key)).isEmpty(), "retry after a failure is allowed");
    }

    @Test
    void invalidKeyIsRejected() {
        ApiException e = assertThrows(ApiException.class,
                () -> tx.execute(st -> idempotency.claimOrReplay(7L, "short")));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
    }

    @Test
    void tenSimultaneousPressesPlaceTheOrdersOnce() throws Exception {
        String key = UUID.randomUUID().toString();
        int presses = 10;
        ExecutorService pool = Executors.newFixedThreadPool(presses);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger placed = new AtomicInteger(), replayed = new AtomicInteger();
        List<Future<?>> all = new ArrayList<>();
        for (int i = 0; i < presses; i++) {
            all.add(pool.submit(() -> {
                start.await();
                tx.executeWithoutResult(st -> {
                    Optional<Map<String, Object>> previous = idempotency.claimOrReplay(7L, key);
                    if (previous.isPresent()) {
                        assertEquals("CK-ONCE", previous.get().get("checkoutCode"));
                        replayed.incrementAndGet();
                        return;
                    }
                    try { Thread.sleep(300); } catch (InterruptedException ignored) { } // placing the orders takes a while
                    idempotency.remember(7L, key, answer("CK-ONCE"));
                    placed.incrementAndGet();
                });
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : all) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();

        assertEquals(1, placed.get(), "orders created once");
        assertEquals(presses - 1, replayed.get(), "the other presses get the same answer");
    }
}
