package com.libseat.ai.analytics;

import com.libseat.ai.*;
import com.libseat.common.Result;
import com.libseat.persistence.model.UserRow;
import jakarta.validation.Valid;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController @RequestMapping("/v1/admin/ai") @RequiredArgsConstructor
public class AiAnalyticsController {
    private final AiService service;
    private final Environment environment;
    @GetMapping("/status") public Result<Map<String,Object>> status(@AuthenticationPrincipal UserRow user){
        service.authorizeAnalytics(user.getId());return Result.success(Map.of("enabled",service.enabled(),"analyticsEnabled",environment.getProperty("analytics.enabled",Boolean.class,false),"analyticsMode",environment.getProperty("analytics.mode","online")));
    }
    @PostMapping("/conversations") public Result<AiConversations.View> create(@AuthenticationPrincipal UserRow user){return Result.success(service.createAnalytics(user));}
    @GetMapping("/conversations/{id}") public Result<AiConversations.View> get(@AuthenticationPrincipal UserRow user,@PathVariable UUID id){return Result.success(service.getAnalytics(user,id));}
    @DeleteMapping("/conversations/{id}") public Result<Void> delete(@AuthenticationPrincipal UserRow user,@PathVariable UUID id){service.deleteAnalytics(user,id);return Result.success();}
    @PostMapping("/conversations/{id}/cancel") public Result<Void> cancel(@AuthenticationPrincipal UserRow user,@PathVariable UUID id,@Valid @RequestBody AiController.CancelRequest body){service.cancelAnalytics(user,id,body.requestId());return Result.success();}
    @PostMapping("/conversations/{id}/messages") public ResponseEntity<SseEmitter> stream(@AuthenticationPrincipal UserRow user,@PathVariable UUID id,@Valid @RequestBody AiController.MessageRequest body){
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).header("Cache-Control","no-store").header("X-Accel-Buffering","no").body(service.streamAnalytics(user,id,body.message()));
    }
}
