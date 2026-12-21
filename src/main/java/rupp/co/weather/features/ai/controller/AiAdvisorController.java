package rupp.co.weather.features.ai.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import rupp.co.weather.features.ai.domain.AiConversation;
import rupp.co.weather.features.ai.dto.AiAskRequestDto;
import rupp.co.weather.features.ai.dto.AiAskResponseDto;
import rupp.co.weather.features.ai.service.AiAdvisorService;
import rupp.co.weather.features.auth.service.JwtService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/ai")
@RequiredArgsConstructor
@Tag(name = "AI Advisor", description = "Khmer/English Multimodal Weather & Farming AI Advisor grounded in live DataEF, Open-Meteo & pgvector PDFs")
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
        return aiAdvisorService.ask(request, userId, resolveClientIp(httpRequest));
    }

    @PostMapping(value = "/ask-stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Stream the AI Weather & Farming Advisor answer token-by-token via Server-Sent Events (SSE)")
    public SseEmitter askStream(
            @Valid @RequestBody AiAskRequestDto request,
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            HttpServletRequest httpRequest
    ) {
        Long userId = principal != null ? principal.userId() : null;
        return aiAdvisorService.streamAsk(request, userId, resolveClientIp(httpRequest));
    }

    @PostMapping(value = "/ask-image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a crop, leaf, soil, or field photo (JPEG/PNG/WebP <= 10MB) for multimodal AI diagnosis grounded in live weather & PDFs")
    public AiAskResponseDto askWithImage(
            @RequestParam("image") MultipartFile image,
            @RequestParam("code") String code,
            @RequestParam(value = "crop", required = false, defaultValue = "RICE_WET") String crop,
            @RequestParam(value = "question", required = false) String question,
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            HttpServletRequest httpRequest
    ) {
        Long userId = principal != null ? principal.userId() : null;
        return aiAdvisorService.askWithImage(image, code, crop, question, userId, resolveClientIp(httpRequest));
    }

    @PostMapping(
            value = "/ask-image-stream",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE
    )
    @Operation(summary = "Upload a crop/field photo and stream the multimodal AI diagnosis token-by-token via SSE")
    public SseEmitter askWithImageStream(
            @RequestParam("image") MultipartFile image,
            @RequestParam("code") String code,
            @RequestParam(value = "crop", required = false, defaultValue = "RICE_WET") String crop,
            @RequestParam(value = "question", required = false) String question,
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            HttpServletRequest httpRequest
    ) {
        Long userId = principal != null ? principal.userId() : null;
        return aiAdvisorService.streamAskWithImage(image, code, crop, question, userId, resolveClientIp(httpRequest));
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
