package com.libseat.ai.knowledge;

import com.libseat.common.Result;
import com.libseat.persistence.model.UserRow;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/v1/ai/knowledge") @RequiredArgsConstructor
public class KnowledgeController {
    private final KnowledgeService service;
    @GetMapping("/sources/{source}/sections/{section}")
    public Result<KnowledgeStore.SectionView> section(@AuthenticationPrincipal UserRow user, @PathVariable String source,
            @PathVariable String section, @RequestParam String version) {
        return Result.success(service.section(source, section, version, user.getRole()));
    }
}
