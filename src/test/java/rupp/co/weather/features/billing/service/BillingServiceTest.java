package rupp.co.weather.features.billing.service;

import org.junit.jupiter.api.Test;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.billing.config.BakongProperties;
import rupp.co.weather.features.billing.domain.PaymentTransaction;
import rupp.co.weather.features.billing.domain.SubscriptionPlan;
import rupp.co.weather.features.billing.dto.CheckoutRequestDto;
import rupp.co.weather.features.billing.repository.PaymentTransactionRepository;
import rupp.co.weather.features.billing.repository.SubscriptionPlanRepository;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BillingServiceTest {
    /** API access is not built, so the plan that promises it can be neither listed nor bought, even through the API. */
    @Test void planWithApiAccessIsNotOnSale() {
        var pro = SubscriptionPlan.builder().code("PRO_FARM").priceUsd(2.99).active(true).build();
        var business = SubscriptionPlan.builder().code("BUSINESS").priceUsd(19.99).apiAccess(true).active(true).build();
        var plans = mock(SubscriptionPlanRepository.class);
        var payments = mock(PaymentTransactionRepository.class);
        var bakong = new BakongProperties();
        bakong.setMockMode(true);
        when(plans.findByActiveTrueOrderByPriceUsdAsc()).thenReturn(List.of(pro, business));
        when(plans.findById("BUSINESS")).thenReturn(Optional.of(business));
        var billing = new BillingService(plans, null, payments, null, bakong, null, null);

        assertEquals(List.of(pro), billing.listPlans());
        var refused = assertThrows(ApiException.class, () -> billing.createKhqrCheckout(1L, new CheckoutRequestDto("business")));
        assertEquals("This plan is not on sale", refused.getMessage());
        verifyNoInteractions(payments);
    }

    @Test void verificationRequiresExactMerchantAmountAndCurrency() {
        assertFalse(new BakongProperties().isMockMode());
        var tx = PaymentTransaction.builder().currency("USD").amount(2.99).build();
        var data = new ObjectMapper().createObjectNode();
        assertFalse(BillingService.matchesPayment(tx, data, "merchant"));
        data.put("toAccountId", "merchant").put("currency", "USD").put("amount", 2.99);
        assertTrue(BillingService.matchesPayment(tx, data, "merchant"));
        assertFalse(BillingService.matchesPayment(tx, data, "other"));
        assertFalse(BillingService.matchesPayment(tx, data.put("amount", 2.98), "merchant"));
        assertFalse(BillingService.matchesPayment(tx, data.put("amount", 2.99).put("currency", "KHR"), "merchant"));
    }
}
