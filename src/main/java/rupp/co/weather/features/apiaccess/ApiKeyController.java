package rupp.co.weather.features.apiaccess;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.auth.service.JwtService;

/** The signed-in person's own keys. */
@RestController
@RequestMapping("/api/v1/auth/api-keys")
@RequiredArgsConstructor
@Tag(name = "API keys", description = "Create, list and delete the signed-in user's API keys")
public class ApiKeyController {

    private final ApiKeyService keys;

    record NewKeyRequest(@NotBlank @Size(max = 60) String name) {}

    @GetMapping
    public ApiKeyService.OverviewDto overview(@AuthenticationPrincipal JwtService.JwtPrincipal principal) {
        return keys.overview(principal.userId());
    }

    @PostMapping
    public ApiKeyService.NewKeyDto create(@AuthenticationPrincipal JwtService.JwtPrincipal principal,
                                          @Valid @RequestBody NewKeyRequest request) {
        return keys.create(principal.userId(), request.name());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@AuthenticationPrincipal JwtService.JwtPrincipal principal, @PathVariable long id) {
        keys.revoke(principal.userId(), id);
    }
}
