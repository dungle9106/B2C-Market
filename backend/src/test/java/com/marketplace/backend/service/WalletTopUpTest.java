package com.marketplace.backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketplace.backend.entity.ShoppiPayTransaction;
import com.marketplace.backend.entity.WalletTopUp;
import com.marketplace.backend.repository.ShoppiPayTransactionRepository;
import com.marketplace.backend.repository.ShoppiPayWalletRepository;
import com.marketplace.backend.repository.WalletTopUpRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

/**
 * Wallet top-ups through VNPay against a real PostgreSQL (database "shoppi_test", as StockConcurrencyTest; skipped
 * without it). VNPay itself is mocked: whether a query string's signature is valid, and what querydr answers.
 * What is under test: the wallet is credited only for a confirmed payment of the right amount, and exactly once,
 * even when the buyer's return and VNPay's IPN arrive at the same moment.
 */
@DataJpaTest(showSql = false, properties = {
        "spring.datasource.url=${TEST_DATABASE_URL:jdbc:postgresql://localhost:5433/shoppi_test}",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(WalletTopUpService.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED) // each call commits on its own, like real requests
@EnabledIf("databaseReachable")
class WalletTopUpTest {

    @Autowired WalletTopUpService service;
    @Autowired WalletTopUpRepository topUps;
    @Autowired ShoppiPayWalletRepository wallets;
    @Autowired ShoppiPayTransactionRepository transactions;
    @Autowired JdbcTemplate jdbc;
    @MockBean VnpayService vnpay;

    long user;

    static boolean databaseReachable() {
        String host = System.getenv().getOrDefault("TEST_DB_HOST", "localhost");
        int port = Integer.parseInt(System.getenv().getOrDefault("TEST_DB_PORT", "5433"));
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 500);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @BeforeEach
    void setUp() {
        user = ThreadLocalRandom.current().nextLong(1_000_000, 9_000_000);
        when(vnpay.signatureValid(anyMap())).thenAnswer(i -> !"bad".equals(((Map<?, ?>) i.getArgument(0)).get("vnp_SecureHash")));
    }

    private WalletTopUp pending(long amount) {
        return topUps.save(WalletTopUp.builder().userId(user).amount(BigDecimal.valueOf(amount))
                .txnRef(WalletTopUpService.PREFIX + UUID.randomUUID().toString().substring(0, 12)).status(WalletTopUp.Status.PENDING).build());
    }

    private static Map<String, String> vnp(WalletTopUp t, long amount, String code) {
        Map<String, String> p = new HashMap<>();
        p.put("vnp_TxnRef", t.getTxnRef());
        p.put("vnp_Amount", String.valueOf(amount * 100));
        p.put("vnp_ResponseCode", code);
        p.put("vnp_TransactionStatus", code);
        p.put("vnp_TransactionNo", "1400" + ThreadLocalRandom.current().nextInt(1000, 9999));
        p.put("vnp_BankCode", "NCB");
        p.put("vnp_PayDate", "20261207143000");
        p.put("vnp_SecureHash", "ok");
        return p;
    }

    private BigDecimal balance() {
        return wallets.findById(user).map(w -> w.getBalance()).orElse(BigDecimal.ZERO);
    }

    private long topUpLines() {
        return transactions.findAll().stream().filter(x -> x.getUserId() == user && x.getType() == ShoppiPayTransaction.Type.TOP_UP).count();
    }

    @Test
    void paidReturnCreditsOnceAndTheIpnAfterItIsAlreadyConfirmed() {
        WalletTopUp t = pending(100_000);
        Map<String, Object> r = service.handleReturn(vnp(t, 100_000, "00"));
        assertThat(r.get("success")).isEqualTo(true);
        assertThat(balance()).isEqualByComparingTo("100000");

        assertThat(service.handleIpn(vnp(t, 100_000, "00")).get("RspCode")).isEqualTo("02");
        service.handleReturn(vnp(t, 100_000, "00"));   // the buyer reloads the return page
        assertThat(balance()).isEqualByComparingTo("100000");
        assertThat(topUpLines()).isEqualTo(1);
        assertThat(topUps.findByTxnRef(t.getTxnRef()).orElseThrow().getStatus()).isEqualTo(WalletTopUp.Status.PAID);
    }

    @Test
    void ipnAloneConfirms() {
        WalletTopUp t = pending(50_000);
        assertThat(service.handleIpn(vnp(t, 50_000, "00")).get("RspCode")).isEqualTo("00");
        assertThat(balance()).isEqualByComparingTo("50000");
    }

    @Test
    void wrongAmountOrSignatureNeverCredits() {
        WalletTopUp t = pending(200_000);
        assertThat(service.handleIpn(vnp(t, 2_000, "00")).get("RspCode")).isEqualTo("04");
        Map<String, String> forged = vnp(t, 200_000, "00");
        forged.put("vnp_SecureHash", "bad");
        assertThat(service.handleIpn(forged).get("RspCode")).isEqualTo("97");
        assertThat(service.handleIpn(Map.of("vnp_TxnRef", "NAPunknown", "vnp_SecureHash", "ok")).get("RspCode")).isEqualTo("01");
        assertThat(balance()).isEqualByComparingTo("0");
        assertThat(topUps.findByTxnRef(t.getTxnRef()).orElseThrow().getStatus()).isEqualTo(WalletTopUp.Status.PENDING);
    }

    @Test
    void cancelledOnVnpayFailsWithVnpaysMessage() {
        when(vnpay.signatureValid(anyMap())).thenReturn(true);
        WalletTopUp t = pending(100_000);
        Map<String, Object> r = service.handleReturn(vnp(t, 100_000, "24"));
        assertThat(r.get("success")).isEqualTo(false);
        WalletTopUp saved = topUps.findByTxnRef(t.getTxnRef()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(WalletTopUp.Status.FAILED);
        assertThat(saved.getGatewayMessage()).isEqualTo(VnpayService.responseMessage("24"));
        assertThat(balance()).isEqualByComparingTo("0");
    }

    @Test
    void returnAndIpnAtTheSameMomentCreditOnce() throws Exception {
        for (int round = 0; round < 5; round++) {
            WalletTopUp t = pending(30_000);
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(4);
            List<Future<?>> calls = new ArrayList<>();
            for (int k = 0; k < 4; k++) {
                boolean ipn = k % 2 == 0;
                calls.add(pool.submit(() -> {
                    start.await();
                    return ipn ? service.handleIpn(vnp(t, 30_000, "00")) : service.handleReturn(vnp(t, 30_000, "00"));
                }));
            }
            start.countDown();
            for (Future<?> f : calls) f.get(30, TimeUnit.SECONDS);
            pool.shutdown();
        }
        assertThat(balance()).isEqualByComparingTo("150000");   // 5 top-ups x 30 000, each once
        assertThat(topUpLines()).isEqualTo(5);
    }

    @Test
    void staleTopUpIsAskedToVnpayBeforeExpiring() throws Exception {
        WalletTopUp paid = pending(70_000), abandoned = pending(80_000);
        for (WalletTopUp t : List.of(paid, abandoned)) {   // older than the expiry window (created_at is not updatable through JPA)
            jdbc.update("update wallet_top_ups set created_at = ? where id = ?",
                    LocalDateTime.now().minusMinutes(WalletTopUpService.EXPIRE_AFTER_MINUTES + 5), t.getId());
        }
        var json = new ObjectMapper();
        when(vnpay.queryTransaction(eq(paid.getTxnRef()), any(), anyString())).thenReturn(json.readTree(
                "{\"vnp_ResponseCode\":\"00\",\"vnp_TransactionStatus\":\"00\",\"vnp_Amount\":\"7000000\",\"vnp_TransactionNo\":\"14001234\",\"vnp_BankCode\":\"NCB\"}"));
        when(vnpay.queryTransaction(eq(abandoned.getTxnRef()), any(), anyString())).thenReturn(null);

        service.expireStale();

        assertThat(topUps.findByTxnRef(paid.getTxnRef()).orElseThrow().getStatus()).isEqualTo(WalletTopUp.Status.PAID);
        assertThat(topUps.findByTxnRef(abandoned.getTxnRef()).orElseThrow().getStatus()).isEqualTo(WalletTopUp.Status.EXPIRED);
        assertThat(balance()).isEqualByComparingTo("70000");
    }

    @Test
    void lateSuccessAfterAFailureStillCredits() {
        WalletTopUp t = pending(90_000);
        service.handleReturn(vnp(t, 90_000, "24"));                 // the buyer saw "cancelled"
        assertThat(service.handleIpn(vnp(t, 90_000, "00")).get("RspCode")).isEqualTo("00");   // but the bank took the money
        assertThat(balance()).isEqualByComparingTo("90000");
    }
}
