package com.libseat.controller;

import com.libseat.common.Result;
import com.libseat.service.AnalyticsService;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/admin/analytics")
@RequiredArgsConstructor
public class AnalyticsController {
    private final AnalyticsService service;
    @GetMapping("/filters")
    public Result<Map<String,Object>> filters() { return Result.success(service.filters()); }

    @GetMapping("/dashboard")
    public Result<Map<String,Object>> dashboard(
            @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required=false) UUID libraryId,@RequestParam(required=false) Integer floor,
            @RequestParam(required=false) String area) {
        return Result.success(service.dashboard(dateFrom,dateTo,libraryId,floor,area));
    }
}
