package rupp.co.weather.features.billing.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "subscription_plans")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SubscriptionPlan {

    @Id
    @Column(length = 32)
    private String code;

    @Column(name = "name_en", nullable = false, length = 100)
    private String nameEn;

    @Column(name = "name_kh", nullable = false, length = 100)
    private String nameKh;

    @Column(name = "price_usd", nullable = false)
    private double priceUsd;

    @Column(name = "duration_days", nullable = false)
    private int durationDays;

    @Column(name = "max_favorite_locations", nullable = false)
    private int maxFavoriteLocations;

    @Column(name = "ai_daily_limit", nullable = false)
    private int aiDailyLimit;

    @Column(name = "api_access", nullable = false)
    private boolean apiAccess;

    @Column(nullable = false)
    private boolean active;
}
