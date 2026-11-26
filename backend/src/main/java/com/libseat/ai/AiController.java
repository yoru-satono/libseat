package com.libseat.ai;

import com.libseat.common.Result;
import com.libseat.entity.User;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/v1/ai")
@RequiredArgsConstructor
public class AiController {
    public record MessageRequest(@NotBlank @Size(max = 2000) String message) {}
    public record CancelRequest(@NotNull UUID requestId) {}
    private final AiService service;

    @GetMapping("/status")
    public Result<Map<String, Boolean>> status() { return Result.success(Map.of("enabled", service.enabled())); }

    @PostMapping("/conversations")
    public Result<AiConversations.View> create(@AuthenticationPrincipal User user) { return Result.success(service.create(user.getId())); }

    @GetMapping("/conversations/{id}")
    public Result<AiConversations.View> get(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        return Result.success(service.get(user.getId(), id));
    }

    @DeleteMapping("/conversations/{id}")
    public Result<Void> delete(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        service.delete(user.getId(), id); return Result.success();
    }

    @PostMapping("/conversations/{id}/messages")
    public ResponseEntity<SseEmitter> message(@AuthenticationPrincipal User user, @PathVariable UUID id,
                                             @Valid @RequestBody MessageRequest request) {
        var emitter = service.stream(user.getId(), id, request.message());
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
                .header("Cache-Control", "no-store").header("X-Accel-Buffering", "no").body(emitter);
    }

    @PostMapping("/conversations/{id}/cancel")
    public Result<Void> cancel(@AuthenticationPrincipal User user, @PathVariable UUID id,
                               @Valid @RequestBody CancelRequest request) {
        service.cancel(user.getId(), id, request.requestId()); return Result.success();
    }
}
