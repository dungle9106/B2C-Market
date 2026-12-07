package com.marketplace.backend.service.forecast;

import java.time.LocalDate;
import java.util.Map;

/** Test access to the package-private pure forecast. */
public final class RevenueForecastTestAccess {
    private RevenueForecastTestAccess() {}

    public static Map<String, Object> forecast(double[] sales, LocalDate start, LocalDate today) {
        return RevenueForecastService.forecast(sales, start, today, 0);
    }
}
