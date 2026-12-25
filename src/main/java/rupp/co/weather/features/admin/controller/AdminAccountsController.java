package rupp.co.weather.features.admin.controller;

import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.admin.dto.PageDto;
import rupp.co.weather.features.admin.service.AdminAccountsService;
import rupp.co.weather.features.apiaccess.ApiKeyService;
import rupp.co.weather.features.auth.service.JwtService;
import rupp.co.weather.features.billing.service.BillingService;

import java.util.List;

/** Everything under /api/v1/admin needs the administrator role, see SecurityConfig. */
@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
@Tag(name = "Admin", description = "Accounts, payments and API customers")
public class AdminAccountsController {

    private final AdminAccountsService accounts;
    private final ApiKeyService apiKeys;
    private final BillingService billing;

    @GetMapping("/users")
    public PageDto<AdminAccountsService.UserRow> users(@RequestParam(name = "q", required = false) String search,
                                                       @RequestParam(defaultValue = "0") int page) {
        return accounts.users(search, page);
    }

    @GetMapping("/payments")
    public PageDto<AdminAccountsService.PaymentRow> payments(@RequestParam(required = false) String status,
                                                             @RequestParam(defaultValue = "0") int page) {
        return accounts.payments(status, page);
    }

    /** Only after the administrator has seen the money in the shop's Bakong account. */
    @PostMapping("/payments/{id}/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void confirmPayment(@AuthenticationPrincipal JwtService.JwtPrincipal admin, @PathVariable long id) {
        billing.confirmByAdmin(admin.userId(), id);
    }

    @GetMapping("/api-customers")
    public List<ApiKeyService.CustomerDto> apiCustomers() {
        return apiKeys.customers();
    }

    @DeleteMapping("/api-keys/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelKey(@AuthenticationPrincipal JwtService.JwtPrincipal admin, @PathVariable long id) {
        apiKeys.revokeAsAdmin(admin.userId(), id);
    }
}
