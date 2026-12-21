package rupp.co.weather.features.ai.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import rupp.co.weather.features.ai.domain.AiConversation;
import rupp.co.weather.features.ai.dto.AiAskResponseDto;
import rupp.co.weather.features.ai.service.AiAdvisorService;
import rupp.co.weather.features.auth.service.JwtService;

import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/v1/ai")
@RequiredArgsConstructor
@Tag(name = "AI Advisor", description = "Khmer/English Multimodal Weather & Farming AI Advisor grounded in live DataEF, Open-Meteo & pgvector PDFs")
public class AiAdvisorController {

    private final AiAdvisorService aiAdvisorService;

    @Value("${app.security.rate-limit.trust-proxy-headers:false}")
    private boolean trustProxyHeaders;

    @PostMapping(value = "/ask", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Ask the AI Advisor (just type a question and/or upload a photo; location code & crop are optional and auto-detected) — returns full JSON")
    public AiAskResponseDto ask(
            @RequestParam(value = "code", required = false) String code,
            @RequestParam(value = "crop", required = false) String crop,
            @RequestParam(value = "question", required = false) String question,
            @RequestParam(value = "image", required = false) MultipartFile image,
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            HttpServletRequest httpRequest
    ) {
        Long userId = principal != null ? principal.userId() : null;
        return aiAdvisorService.ask(code, crop, question, image, userId, resolveClientIp(httpRequest));
    }

    @PostMapping(
            value = "/ask-stream",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE
    )
    @Operation(summary = "Ask the AI Advisor (just type a question and/or upload a photo; location code & crop are optional and auto-detected) — streams token-by-token via SSE")
    public ResponseEntity<SseEmitter> askStream(
            @RequestParam(value = "code", required = false) String code,
            @RequestParam(value = "crop", required = false) String crop,
            @RequestParam(value = "question", required = false) String question,
            @RequestParam(value = "image", required = false) MultipartFile image,
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            HttpServletRequest httpRequest
    ) {
        Long userId = principal != null ? principal.userId() : null;
        SseEmitter emitter = aiAdvisorService.streamAsk(code, crop, question, image, userId, resolveClientIp(httpRequest));
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "event-stream", StandardCharsets.UTF_8))
                .header("X-Accel-Buffering", "no")
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .body(emitter);
    }

    @GetMapping("/history")
    @Operation(summary = "View the authenticated user's recent AI Advisor conversations")
    public List<AiConversation> history(@AuthenticationPrincipal JwtService.JwtPrincipal principal) {
        return aiAdvisorService.getRecentHistory(principal.userId());
    }

    private String resolveClientIp(HttpServletRequest httpRequest) {
        String ip = httpRequest.getRemoteAddr();
        if (trustProxyHeaders) {
            String forwarded = httpRequest.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                ip = forwarded.split(",")[0].trim();
            }
        }
        return ip;
    }
}
