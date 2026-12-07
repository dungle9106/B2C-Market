package com.marketplace.backend.service.forecast;

import com.marketplace.backend.entity.Shop;
import com.marketplace.backend.exception.ApiException;
import com.marketplace.backend.repository.ShopRepository;
import com.marketplace.backend.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * "Dự báo doanh thu" of the seller dashboard: the shop's daily sales (orders that count as a sale, by order day)
 * are fitted with the same forecaster as the stock forecast (StockForecaster: Holt / moving averages with a weekly
 * season, chosen by rolling-origin validation), then
 *  - the next 30 days day by day, with an 80% range (the spread of past one-day errors);
 *  - the totals for 7 / 30 days and this month (sold so far + forecast for the days left);
 *  - honesty check: the model is refitted 28 days ago and its forecast compared with what really happened,
 *    next to the plain "average of the last 28 days" baseline.
 */
@Service
@RequiredArgsConstructor
public class RevenueForecastService {

    static final int HISTORY_DAYS = 180;
    static final int HORIZON = 30;
    static final int BACKTEST_DAYS = 28;
    private static final double Z80 = 1.28;
    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

    private final NamedParameterJdbcTemplate jdbc;
    private final ShopRepository shopRepository;

    public Map<String, Object> forMyShop() {
        Shop shop = shopRepository.findBySellerId(CurrentUser.id())
                .orElseThrow(() -> new ApiException("Bạn chưa có shop", HttpStatus.BAD_REQUEST));
        LocalDate today = LocalDate.now(VIETNAM);
        LocalDate start = today.minusDays(HISTORY_DAYS);
        double[] sales = new double[HISTORY_DAYS];   // start .. yesterday
        double[] todaySoFar = {0};
        jdbc.query("""
                select cast(created_at as date) as d, sum(total) as s from orders
                where shop_id = :shop and created_at >= :from and status not in ('CANCELLED', 'REFUNDED', 'AWAITING_PAYMENT')
                group by 1""", new MapSqlParameterSource("shop", shop.getId()).addValue("from", Date.valueOf(start)), rs -> {
            LocalDate d = rs.getDate("d").toLocalDate();
            int i = (int) (d.toEpochDay() - start.toEpochDay());
            if (i >= 0 && i < HISTORY_DAYS) sales[i] = rs.getDouble("s");
            else if (d.equals(today)) todaySoFar[0] = rs.getDouble("s");
        });
        return forecast(sales, start, today, todaySoFar[0]);
    }

    /** sales: one value per day from start to yesterday. Pure, for the tests. */
    static Map<String, Object> forecast(double[] sales, LocalDate start, LocalDate today, double todaySoFar) {
        int first = 0;
        while (first < sales.length && sales[first] == 0) first++;   // a young shop: its history starts at the first sale
        double[] y = Arrays.copyOfRange(sales, Math.min(first, sales.length), sales.length);
        LocalDate yStart = start.plusDays(first);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("historyDays", y.length);
        if (y.length < 14) {
            out.put("enough", false);
            out.put("message", "Cần ít nhất 14 ngày có doanh thu để dự báo");
            return out;
        }
        int weekday = yStart.getDayOfWeek().getValue() - 1;
        StockForecaster.Fit model = StockForecaster.fit(y, weekday);
        // gate, as for the other models: when the forecaster lost to the plain 28-day average on the backtest, use the average
        Map<String, Object> bt = backtest(y, weekday);
        boolean useBaseline = bt != null && ((Number) bt.get("wape")).doubleValue() > ((Number) bt.get("baselineWape")).doubleValue();
        Forecast fit = useBaseline ? Forecast.average(y) : Forecast.of(model);

        List<Map<String, Object>> days = new ArrayList<>();
        double total7 = 0, total30 = 0;
        for (int h = 1; h <= HORIZON; h++) {
            double f = fit.forecast(h);
            double spread = Z80 * fit.sigma();
            days.add(Map.of("date", today.plusDays(h - 1).toString(), "value", Math.round(f),
                    "low", Math.round(Math.max(0, f - spread)), "high", Math.round(f + spread)));
            if (h <= 7) total7 += f;
            total30 += f;
        }
        List<Map<String, Object>> history = new ArrayList<>();
        for (int i = Math.max(0, y.length - 60); i < y.length; i++) history.add(Map.of("date", yStart.plusDays(i).toString(), "value", Math.round(y[i])));

        double last30 = 0, last7 = 0;
        for (int i = Math.max(0, y.length - 30); i < y.length; i++) last30 += y[i];
        for (int i = Math.max(0, y.length - 7); i < y.length; i++) last7 += y[i];

        // this month: sold up to yesterday + the forecast from today to the end of the month
        double monthSoFar = 0;
        for (int i = 0; i < y.length; i++) if (!yStart.plusDays(i).isBefore(today.withDayOfMonth(1))) monthSoFar += y[i];
        int left = today.lengthOfMonth() - today.getDayOfMonth() + 1;
        double monthRest = 0;
        for (int h = 1; h <= left; h++) monthRest += fit.forecast(h);

        out.put("enough", true);
        out.put("method", fit.method());
        out.put("model", model.method());
        out.put("usedBaseline", useBaseline);
        out.put("seasonal", model.seasonal());
        out.put("next7", Math.round(total7));
        out.put("next30", Math.round(total30));
        out.put("next30Low", Math.round(Math.max(0, total30 - Z80 * fit.sigma() * Math.sqrt(HORIZON))));
        out.put("next30High", Math.round(total30 + Z80 * fit.sigma() * Math.sqrt(HORIZON)));
        out.put("last7", Math.round(last7));
        out.put("last30", Math.round(last30));
        out.put("changePercent", last30 == 0 ? null : Math.round((total30 - last30) / last30 * 1000) / 10.0);
        out.put("monthSoFar", Math.round(monthSoFar));
        out.put("todaySoFar", Math.round(todaySoFar));
        out.put("monthProjected", Math.round(monthSoFar + Math.max(monthRest, todaySoFar)));
        out.put("weekdayIndex", model.seasonal() ? weekdayIndex(model, weekday, y.length) : null);
        out.put("backtest", bt);
        out.put("history", history);
        out.put("forecast", days);
        return out;
    }

    /** what is served: the fitted forecaster, or the flat average of the last 28 days */
    interface Forecast {
        double forecast(int h);
        double sigma();
        String method();

        static Forecast of(StockForecaster.Fit f) {
            return new Forecast() {
                public double forecast(int h) { return f.forecast(h); }
                public double sigma() { return f.sigma(); }
                public String method() { return f.method(); }
            };
        }

        static Forecast average(double[] y) {
            int w = Math.min(28, y.length);
            double mean = 0;
            for (int i = y.length - w; i < y.length; i++) mean += y[i];
            mean /= w;
            double var = 0;
            for (int i = y.length - w; i < y.length; i++) var += (y[i] - mean) * (y[i] - mean);
            double m = mean, sd = w > 1 ? Math.sqrt(var / (w - 1)) : 0;
            return new Forecast() {
                public double forecast(int h) { return m; }
                public double sigma() { return sd; }
                public String method() { return "Trung bình 28 ngày (mô hình kém hơn khi kiểm tra lại nên không dùng)"; }
            };
        }
    }

    /** the season factor of Monday .. Sunday (1 = an average day) */
    private static List<Double> weekdayIndex(StockForecaster.Fit fit, int firstWeekday, int n) {
        double[] s = fit.season();
        List<Double> out = new ArrayList<>();
        for (int d = 0; d < 7; d++) out.add(Math.round(s[d] * 100) / 100.0);
        return out;
    }

    /**
     * Refit BACKTEST_DAYS ago, forecast those days, compare with what was sold: the error of the 28-day total and the
     * day-by-day weighted error (WAPE), for the model and for the flat 28-day average.
     */
    static Map<String, Object> backtest(double[] y, int firstWeekday) {
        int cut = y.length - BACKTEST_DAYS;
        if (cut < 28) return null;
        double[] train = Arrays.copyOf(y, cut);
        StockForecaster.Fit fit = StockForecaster.fit(train, firstWeekday);
        double avg = 0;
        for (int i = cut - 28; i < cut; i++) avg += train[i];
        avg /= 28;
        double actual = 0, model = 0, base = 0, absModel = 0, absBase = 0;
        for (int h = 1; h <= BACKTEST_DAYS; h++) {
            double a = y[cut + h - 1], f = fit.forecast(h);
            actual += a;
            model += f;
            base += avg;
            absModel += Math.abs(a - f);
            absBase += Math.abs(a - avg);
        }
        if (actual == 0) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("days", BACKTEST_DAYS);
        m.put("actual", Math.round(actual));
        m.put("forecast", Math.round(model));
        m.put("totalErrorPercent", Math.round(Math.abs(model - actual) / actual * 1000) / 10.0);
        m.put("baselineTotalErrorPercent", Math.round(Math.abs(base - actual) / actual * 1000) / 10.0);
        m.put("wape", Math.round(absModel / actual * 1000) / 10.0);
        m.put("baselineWape", Math.round(absBase / actual * 1000) / 10.0);
        return m;
    }
}
