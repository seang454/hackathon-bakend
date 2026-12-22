package rupp.co.weather.features.alerts.controller;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.alerts.domain.AlertRule;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.dto.AlertRuleRequestDto;
import rupp.co.weather.features.alerts.dto.FloodRiskDto;
import rupp.co.weather.features.alerts.service.AlertService;
import rupp.co.weather.features.auth.service.JwtService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/alerts")
@RequiredArgsConstructor
@Tag(name = "Alerts", description = "Weather alert rules, active alerts, and flood risk monitor")
public class AlertController {

    private final AlertService alertService;

    @GetMapping
    public List<WeatherAlert> listAlerts(@AuthenticationPrincipal JwtService.JwtPrincipal principal,
                                         @RequestParam(required = false) String code) {
        return alertService.listActiveAlerts(code, principal == null ? null : principal.userId());
    }

    @GetMapping("/rules")
    public List<AlertRule> listRules(@AuthenticationPrincipal JwtService.JwtPrincipal principal) {
        boolean isAdmin = "ROLE_ADMIN".equals(principal.role());
        return alertService.listActiveRules(principal.userId(), isAdmin);
    }

    @PostMapping("/rules")
    public AlertRule addRule(
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            @Valid @RequestBody AlertRuleRequestDto request
    ) {
        return alertService.createRule(principal.userId(), request);
    }

    @DeleteMapping("/rules/{id}")
    public void removeRule(
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            @PathVariable Long id
    ) {
        boolean isAdmin = "ROLE_ADMIN".equals(principal.role());
        alertService.deleteRule(principal.userId(), isAdmin, id);
    }

    @PostMapping("/evaluate")
    public List<WeatherAlert> evaluateNow() {
        return alertService.evaluateAllRules();
    }

    @GetMapping("/flood-risk")
    public FloodRiskDto floodRisk(@RequestParam String code) {
        return alertService.getFloodRisk(code);
    }
}
