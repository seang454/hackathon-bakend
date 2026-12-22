package rupp.co.weather.features.billing.service;

import org.junit.jupiter.api.Test;
import rupp.co.weather.features.billing.config.BakongProperties;
import rupp.co.weather.features.billing.domain.PaymentTransaction;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

class BillingServiceTest {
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
