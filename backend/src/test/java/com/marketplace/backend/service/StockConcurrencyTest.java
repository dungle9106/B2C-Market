package com.marketplace.backend.service;

import com.marketplace.backend.entity.*;
import com.marketplace.backend.exception.ApiException;
import com.marketplace.backend.repository.InventoryLogRepository;
import com.marketplace.backend.repository.ProductRepository;
import com.marketplace.backend.repository.ProductVariantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Many buyers checking out the same products at the same moment (flash sale), against a real PostgreSQL:
 * the exact calls CheckoutService.placeOrders makes - StockService.lockProducts, then take() per line -
 * each buyer in its own transaction on its own thread.
 *
 * Needs the database "shoppi_test" on the local PostgreSQL (create database shoppi_test;), same user and
 * password as the app. Hibernate creates the tables and drops them afterwards; the real "marketplace"
 * data is never touched. Skipped when no PostgreSQL is listening (TEST_DB_HOST / TEST_DB_PORT, default
 * localhost:5433), so a plain "mvn test" still passes on a machine without it.
 */
@DataJpaTest(showSql = false, properties = {
        "spring.datasource.url=${TEST_DATABASE_URL:jdbc:postgresql://localhost:5433/shoppi_test}",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.hikari.maximum-pool-size=40"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(StockService.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED) // every buyer commits on its own, like real requests
@EnabledIf("databaseReachable")
class StockConcurrencyTest {

    @Autowired StockService stockService;
    @Autowired ProductRepository productRepository;
    @Autowired ProductVariantRepository variantRepository;
    @Autowired InventoryLogRepository logRepository;
    @Autowired jakarta.persistence.EntityManagerFactory emf;
    @Autowired PlatformTransactionManager txManager;
    @MockBean NotificationService notificationService; // "low stock" alerts are not under test

    private TransactionTemplate tx;
    private Shop shop;

    static boolean databaseReachable() {
        String host = System.getenv().getOrDefault("TEST_DB_HOST", "localhost");
        int port = Integer.parseInt(System.getenv().getOrDefault("TEST_DB_PORT", "5433"));
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 1000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @BeforeEach
    void seedShop() {
        tx = new TransactionTemplate(txManager);
        shop = tx.execute(st -> {
            User seller = User.builder().email("seller-" + UUID.randomUUID() + "@test.local")
                    .password("x").fullName("Test seller").role(Role.SELLER).build();
            Shop s = Shop.builder().seller(seller).name("Test shop").build();
            var em = org.springframework.orm.jpa.EntityManagerFactoryUtils.getTransactionalEntityManager(emf);
            em.persist(seller);
            em.persist(s);
            return s;
        });
    }

    private Product newProduct(int stock) {
        return tx.execute(st -> productRepository.save(Product.builder().shop(shop).name("Flash sale item")
                .price(BigDecimal.valueOf(99_000)).stock(stock).build()));
    }

    /** Runs every buyer at the same instant; returns {orders placed, "out of stock" answers, other errors}. */
    private int[] race(int buyers, java.util.function.IntConsumer checkout) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(buyers);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger(), soldOut = new AtomicInteger(), errors = new AtomicInteger();
        List<Future<?>> all = new ArrayList<>();
        for (int i = 0; i < buyers; i++) {
            int buyer = i;
            all.add(pool.submit(() -> {
                try {
                    start.await();
                    tx.executeWithoutResult(st -> checkout.accept(buyer));
                    ok.incrementAndGet();
                } catch (ApiException e) {
                    soldOut.incrementAndGet();
                } catch (Exception e) {
                    errors.incrementAndGet();
                    if (!(e instanceof org.springframework.dao.CannotAcquireLockException)) e.printStackTrace();
                }
                return null;
            }));
        }
        long t0 = System.nanoTime();
        start.countDown();
        for (Future<?> f : all) f.get(60, TimeUnit.SECONDS);
        pool.shutdown();
        System.out.printf("%d buyers: %d placed, %d sold out, %d errors in %d ms%n",
                buyers, ok.get(), soldOut.get(), errors.get(), (System.nanoTime() - t0) / 1_000_000);
        return new int[]{ok.get(), soldOut.get(), errors.get()};
    }

    private void buy(Long productId, Long variantId, int qty, String code) {
        Product p = productRepository.findById(productId).orElseThrow();
        ProductVariant v = variantId == null ? null : variantRepository.findById(variantId).orElseThrow();
        stockService.take(p, v, qty, code);
    }

    @Test
    void hundredBuyersForTenItemsGiveExactlyTenOrders() throws Exception {
        Long id = newProduct(10).getId();

        int[] r = race(100, buyer -> {
            stockService.lockProducts(List.of(id));
            buy(id, null, 1, "T" + buyer);
        });

        assertEquals(10, r[0], "orders placed");
        assertEquals(90, r[1], "buyers told it is sold out");
        assertEquals(0, r[2], "no deadlock / unexpected error");
        Product after = productRepository.findById(id).orElseThrow();
        assertEquals(0, after.getStock(), "never below zero");
        assertEquals(10, after.getSoldCount());
        assertEquals(10, logRepository.findAll().stream().filter(l -> id.equals(l.getProductId())).count(),
                "one inventory log line per order");
    }

    @Test
    void buyersTakingSeveralItemsNeverOversell() throws Exception {
        Long id = newProduct(25).getId();

        // 40 buyers taking 1, 2 or 3 each (80 wanted, 25 in stock)
        int[] r = race(40, buyer -> {
            stockService.lockProducts(List.of(id));
            buy(id, null, buyer % 3 + 1, "Q" + buyer);
        });

        Product after = productRepository.findById(id).orElseThrow();
        assertEquals(0, r[2]);
        assertTrue(after.getStock() >= 0);
        assertEquals(25, after.getStock() + after.getSoldCount(), "every item is either in stock or sold");
    }

    @Test
    void checkoutsWithTheSameProductsInOppositeOrderDoNotDeadlock() throws Exception {
        Long a = newProduct(1_000).getId();
        Long b = newProduct(1_000).getId();

        // half the carts list A then B, the other half B then A: without lockProducts' id order,
        // PostgreSQL would kill some of them with "deadlock detected"
        int[] r = race(60, buyer -> {
            List<Long> lines = buyer % 2 == 0 ? List.of(a, b) : List.of(b, a);
            stockService.lockProducts(lines);
            for (Long id : lines) buy(id, null, 1, "D" + buyer);
        });

        assertEquals(60, r[0]);
        assertEquals(0, r[2]);
        assertEquals(940, productRepository.findById(a).orElseThrow().getStock());
        assertEquals(940, productRepository.findById(b).orElseThrow().getStock());
    }

    /**
     * Control run for the report: the same opposite-order carts WITHOUT lockProducts. The conditional UPDATE
     * still never oversells, but PostgreSQL may abort some buyers with "deadlock detected" (how many depends
     * on timing, so it is printed, not asserted).
     */
    @Test
    void controlRunWithoutIdOrderLocking() throws Exception {
        Long a = newProduct(1_000).getId();
        Long b = newProduct(1_000).getId();

        int[] r = race(60, buyer -> {
            List<Long> lines = buyer % 2 == 0 ? List.of(a, b) : List.of(b, a);
            for (Long id : lines) buy(id, null, 1, "C" + buyer);
        });
        System.out.println("control run without lockProducts: " + r[2] + " buyers aborted by the database");

        Product pa = productRepository.findById(a).orElseThrow();
        assertEquals(1_000, pa.getStock() + pa.getSoldCount(), "still no oversell, only failed checkouts");
        assertEquals(r[0], pa.getSoldCount());
    }

    @Test
    void variantStockIsProtectedToo() throws Exception {
        Product p = newProduct(5);
        Long variantId = tx.execute(st -> variantRepository.save(ProductVariant.builder().product(productRepository.getReferenceById(p.getId()))
                .name("Đỏ / M").extraPrice(BigDecimal.ZERO).stock(5).build())).getId();

        int[] r = race(30, buyer -> {
            stockService.lockProducts(List.of(p.getId()));
            buy(p.getId(), variantId, 1, "V" + buyer);
        });

        assertEquals(5, r[0]);
        assertEquals(0, r[2]);
        assertEquals(0, variantRepository.findById(variantId).orElseThrow().getStock());
        assertEquals(0, productRepository.findById(p.getId()).orElseThrow().getStock());
    }
}
