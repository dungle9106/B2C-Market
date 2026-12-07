package com.marketplace.backend.service.risk;

/** Test access to the package-private offer rule: { percent, maxDiscount, minOrder }. */
public final class RetentionOfferTestAccess {
    private RetentionOfferTestAccess() {}

    public static int[] offer(double probability, double spend, int orders) {
        RetentionCampaignService.Offer o = RetentionCampaignService.offerFor(probability, spend, orders);
        return new int[]{o.percent(), (int) o.maxDiscount(), (int) o.minOrder()};
    }
}
