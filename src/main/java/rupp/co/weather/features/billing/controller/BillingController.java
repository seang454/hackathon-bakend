package rupp.co.weather.features.billing.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.auth.service.JwtService;
import rupp.co.weather.features.billing.domain.SubscriptionPlan;
import rupp.co.weather.features.billing.dto.CheckoutRequestDto;
import rupp.co.weather.features.billing.dto.CheckoutResponseDto;
import rupp.co.weather.features.billing.dto.PaymentStatusDto;
import rupp.co.weather.features.billing.dto.SubscriptionStatusDto;
import rupp.co.weather.features.billing.service.BillingService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/billing")
@RequiredArgsConstructor
@Tag(name = "Billing", description = "Subscription plans and Bakong KHQR checkout & verification (Direct / Cambodia Proxy)")
public class BillingController {

    private final BillingService billingService;

    @GetMapping("/plans")
    @Operation(summary = "List available Free, Pro/Farm, and Business subscription plans")
    public List<SubscriptionPlan> plans() {
        return billingService.listPlans();
    }

    @GetMapping("/subscription")
    @Operation(summary = "Get current user's effective plan and active subscription")
    public SubscriptionStatusDto mySubscription(@AuthenticationPrincipal JwtService.JwtPrincipal principal) {
        return new SubscriptionStatusDto(
                billingService.getEffectivePlan(principal.userId()),
                billingService.getActiveSubscription(principal.userId())
        );
    }

    @PostMapping("/checkout")
    @Operation(summary = "Generate a dynamic Bakong KHQR string & MD5 hash for a paid plan")
    public CheckoutResponseDto checkout(
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            @Valid @RequestBody CheckoutRequestDto request
    ) {
        return billingService.createKhqrCheckout(principal.userId(), request);
    }

    @GetMapping("/pending")
    @Operation(summary = "List the user's unfinished payments, so a closed payment window can be opened again")
    public List<CheckoutResponseDto> pending(@AuthenticationPrincipal JwtService.JwtPrincipal principal) {
        return billingService.listPendingPayments(principal.userId());
    }

    @PostMapping("/cancel/{md5}")
    @Operation(summary = "Cancel an unfinished payment. If Bakong says it was paid, the plan starts instead")
    public PaymentStatusDto cancel(
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            @PathVariable String md5
    ) {
        return billingService.cancelPayment(principal.userId(), md5);
    }

    @GetMapping("/verify/{md5}")
    @Operation(summary = "Payment status. ask=true is for a buyer who says they have paid: Bakong is asked now if possible, otherwise an administrator")
    public PaymentStatusDto verify(
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            @PathVariable String md5,
            @RequestParam(defaultValue = "false") boolean ask
    ) {
        return billingService.verifyPayment(principal.userId(), md5, ask);
    }
}
