package com.libseat.ai.report;

import com.libseat.common.Result;
import com.libseat.dto.PageResult;
import com.libseat.persistence.model.UserRow;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/admin/ai/reports")
@RequiredArgsConstructor
public class AiReportController {
    private final AiReportService service;
    private final AiReportPdf pdf;
    @PostMapping public Result<AiReportView> create(@AuthenticationPrincipal UserRow user,@Valid @RequestBody AiReportView.Request request){return Result.success(service.create(user.getId(),request));}
    @GetMapping public Result<PageResult<AiReportView>> list(@AuthenticationPrincipal UserRow user,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize){return Result.success(service.list(user.getId(),page,pageSize));}
    @GetMapping("/{id}") public Result<AiReportView> get(@AuthenticationPrincipal UserRow user,@PathVariable UUID id){return Result.success(service.get(user.getId(),id));}
    @DeleteMapping("/{id}") public Result<Void> delete(@AuthenticationPrincipal UserRow user,@PathVariable UUID id){service.delete(user.getId(),id);return Result.success();}
    @GetMapping("/{id}/pdf") public ResponseEntity<byte[]> download(@AuthenticationPrincipal UserRow user,@PathVariable UUID id){
        var report=service.get(user.getId(),id);var bytes=pdf.render(report);service.get(user.getId(),id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=libseat-weekly-"+report.query().weekStart()+"-"+report.id()+".pdf").body(bytes);
    }
}
