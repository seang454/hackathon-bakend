package rupp.co.weather.features.billing.dto;

import rupp.co.weather.features.billing.domain.SubscriptionPlan;
import rupp.co.weather.features.billing.domain.UserSubscription;

public record SubscriptionStatusDto(
        SubscriptionPlan effectivePlan,
        UserSubscription activeSubscription
) {
}
