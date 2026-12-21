package rupp.co.weather.features.ai.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.ai.domain.AiConversation;
import rupp.co.weather.features.ai.dto.AiAskRequestDto;
import rupp.co.weather.features.ai.dto.AiAskResponseDto;
import rupp.co.weather.features.ai.service.AiAdvisorService;
import rupp.co.weather.features.auth.service.JwtService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/ai")
@RequiredArgsConstructor
@Tag(name = "AI Advisor", description = "Khmer/English Weather & Farming AI Advisor grounded in live DataEF & Open-Meteo data")
public class AiAdvisorController {

    private final AiAdvisorService aiAdvisorService;

    @Value("${app.security.rate-limit.trust-proxy-headers:false}")
    private boolean trustProxyHeaders;

    @PostMapping("/ask")
    @Operation(summary = "Ask the AI Weather & Farming Advisor a question for any Cambodian location")
    public AiAskResponseDto ask(
            @Valid @RequestBody AiAskRequestDto request,
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            HttpServletRequest httpRequest
    ) {
        Long userId = principal != null ? principal.userId() : null;
        String ip = httpRequest.getRemoteAddr();
        if (trustProxyHeaders) {
            String forwarded = httpRequest.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                ip = forwarded.split(",")[0].trim();
            }
        }
        return aiAdvisorService.ask(request, userId, ip);
    }

    @GetMapping("/history")
    @Operation(summary = "View the authenticated user's recent AI Advisor conversations")
    public List<AiConversation> history(@AuthenticationPrincipal JwtService.JwtPrincipal principal) {
        return aiAdvisorService.getRecentHistory(principal.userId());
    }
}
