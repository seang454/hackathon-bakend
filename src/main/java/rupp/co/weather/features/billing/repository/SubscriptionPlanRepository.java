package rupp.co.weather.features.billing.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.billing.domain.SubscriptionPlan;

import java.util.List;

public interface SubscriptionPlanRepository extends JpaRepository<SubscriptionPlan, String> {

    List<SubscriptionPlan> findByActiveTrueOrderByPriceUsdAsc();
}
