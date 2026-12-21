package rupp.co.weather.features.weather.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import rupp.co.weather.features.weather.service.SseBroadcastService;

@RestController
@RequestMapping("/api/v1/weather")
@RequiredArgsConstructor
@Tag(name = "Weather", description = "Live Server-Sent Events (SSE) weather stream")
public class WeatherSseController {

    private final SseBroadcastService sseBroadcastService;

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Subscribe to real-time weather update notifications via Server-Sent Events (SSE)")
    public SseEmitter stream() {
        return sseBroadcastService.subscribe();
    }
}
