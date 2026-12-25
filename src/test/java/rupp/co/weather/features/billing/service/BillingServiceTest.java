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
    /** A plan that was switched off can be neither listed nor bought, even through the API. */
    @Test void aPlanThatIsSwitchedOffIsNotOnSale() {
        var pro = SubscriptionPlan.builder().code("PRO_FARM").priceUsd(2.99).active(true).build();
        var business = SubscriptionPlan.builder().code("BUSINESS").priceUsd(10.0).apiAccess(true).active(false).build();
        var plans = mock(SubscriptionPlanRepository.class);
        var payments = mock(PaymentTransactionRepository.class);
        var bakong = new BakongProperties();
        bakong.setMockMode(true);
        when(plans.findByActiveTrueOrderByPriceUsdAsc()).thenReturn(List.of(pro));
        when(plans.findById("BUSINESS")).thenReturn(Optional.of(business));
        var billing = new BillingService(plans, null, payments, null, bakong, null, null, null);

        assertEquals(List.of(pro), billing.listPlans());
        var refused = assertThrows(ApiException.class, () -> billing.createKhqrCheckout(1L, new CheckoutRequestDto("business")));
        assertEquals("This plan is not on sale", refused.getMessage());
        verifyNoInteractions(payments);
    }

    /** Bakong allows 100 requests a day. One QR code used to take all of them. */
    @Test void aPaymentThatIsNeverMadeCostsFewRequests() {
        var start = java.time.OffsetDateTime.parse("2026-12-25T13:00:00+07:00");
        var now = start;
        int qr = 0, day = 0;
        while (now.isBefore(start.plusHours(25))) {
            now = BillingService.nextCheck(start, now);
            if (!now.isAfter(start.plusMinutes(5))) qr++;
            day++;
        }
        assertEquals(8, qr);
        assertEquals(14, day);
    }

    @Test void verificationRequiresExactMerchantAmountAndCurrency() {
        assertFalse(new BakongProperties().isMockMode());
        var tx = PaymentTransaction.builder().currency("USD").amount(2.99).build();
        var data = new ObjectMapper().createObjectNode();
        assertFalse(BillingService.matchesPayment(tx, data, "merchant"));
        data.put("toAccountId", "merchant").put("currency", "USD").put("amount", 2.99);
        assertTrue(BillingService.matchesPayment(tx, data, "merchant"));
        assertTrue(BillingService.matchesPayment(tx, data.deepCopy().put("amount", "2.99"), "merchant"));
        assertFalse(BillingService.matchesPayment(tx, data.deepCopy().put("amount", "free"), "merchant"));
        assertFalse(BillingService.matchesPayment(tx, data, "other"));
        assertFalse(BillingService.matchesPayment(tx, data.put("amount", 2.98), "merchant"));
        assertFalse(BillingService.matchesPayment(tx, data.put("amount", 2.99).put("currency", "KHR"), "merchant"));
    }
}
