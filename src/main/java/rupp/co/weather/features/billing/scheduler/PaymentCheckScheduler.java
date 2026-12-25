package rupp.co.weather.features.billing.scheduler;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import rupp.co.weather.features.billing.service.BillingService;

/** Finds payments made after the buyer closed the payment window. Safe with several pods: each check is claimed. */
@Component
@RequiredArgsConstructor
public class PaymentCheckScheduler {

    private final BillingService billingService;

    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    public void checkUnfinishedPayments() {
        billingService.checkUnfinishedPayments();
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 30_000)
    public void tellAdministrators() {
        billingService.tellAdministrators();
    }
}
