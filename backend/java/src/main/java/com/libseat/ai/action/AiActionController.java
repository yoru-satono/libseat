package com.libseat.ai.action;

import com.libseat.common.Messages;

import com.libseat.ai.*;
import com.libseat.common.*;
import com.libseat.persistence.model.UserRow;
import com.libseat.exception.BusinessException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController @RequestMapping("/v1/ai") @RequiredArgsConstructor
public class AiActionController {
    public record Prepare(@NotNull @Pattern(regexp="CREATE|CANCEL") String type, @NotNull UUID sourceResultId, @NotNull UUID targetId) {}
    private final AiActionService actions;
    private final AiService chat;
    private final AiConversations conversations;

    @PostMapping("/conversations/{conversation}/actions")
    public Result<AiActionView> prepare(@AuthenticationPrincipal UserRow user, @PathVariable UUID conversation, @Valid @RequestBody Prepare request) {
        var view=chat.get(user,conversation);
        if(view.generating()) throw new BusinessException(ErrorCode.PARAM_INVALID,Messages.message("aiActionController.message"));
        var source=view.messages().stream().flatMap(t -> t.results().stream()).filter(r -> r.id().equals(request.sourceResultId())).findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.PARAM_INVALID,Messages.message("aiActionController.message2")));
        return Result.success(actions.prepare(user.getId(),user.getRole(),conversation,UUID.randomUUID(),source.id(),
                AiActionSelection.resolve(request.type(),source,request.targetId()),() -> {
                    conversations.checkAudience(user.getId(),conversation,user.getRole()); return true;
                }));
    }
    @GetMapping("/actions/{id}")
    public Result<AiActionView> get(@AuthenticationPrincipal UserRow user,@PathVariable UUID id){return Result.success(actions.get(user.getId(),id));}
    @PostMapping("/actions/{id}/confirm")
    public Result<AiActionView> confirm(@AuthenticationPrincipal UserRow user,@PathVariable UUID id,@RequestBody(required=false) JsonNode body){
        if(body!=null && (!body.isObject() || !body.isEmpty())) throw new BusinessException(ErrorCode.PARAM_INVALID,Messages.message("aiActionController.message3"));
        return Result.success(actions.confirm(user.getId(),id));
    }
    @DeleteMapping("/actions/{id}")
    public Result<AiActionView> dismiss(@AuthenticationPrincipal UserRow user,@PathVariable UUID id){return Result.success(actions.dismiss(user.getId(),id));}
}
