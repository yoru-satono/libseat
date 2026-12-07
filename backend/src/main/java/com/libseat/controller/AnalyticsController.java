package com.libseat.controller;

import com.libseat.common.Result;
import com.libseat.analytics.online.OnlineAnalytics;
import com.libseat.entity.User;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import java.time.LocalDate;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/admin/analytics")
@RequiredArgsConstructor
public class AnalyticsController {
    private final com.libseat.analytics.AnalyticsFacade facade;
    @GetMapping("/filters")
    public Result<?> filters(@AuthenticationPrincipal User user) { return Result.success(facade.filters(user.getId())); }

    @GetMapping("/dashboard")
    public Result<?> dashboard(@AuthenticationPrincipal User user,
            @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required=false) UUID libraryId,@RequestParam(required=false) Integer floor,
            @RequestParam(required=false) String area,@RequestParam(defaultValue="false") boolean includeHours) {
        return Result.success(facade.dashboard(user.getId(),new OnlineAnalytics.Query(dateFrom,dateTo,libraryId,floor,area),includeHours));
    }
    @GetMapping("/waitlist-process")
    public Result<?> waitlistProcess(@AuthenticationPrincipal User user,
        @RequestParam LocalDate dateFrom,@RequestParam LocalDate dateTo,@RequestParam(required=false) UUID libraryId,
        @RequestParam(required=false) Integer floor,@RequestParam(required=false) String area) {
        return Result.success(facade.waitlistProcess(user.getId(),new OnlineAnalytics.Query(dateFrom,dateTo,libraryId,floor,area)));
    }
    @GetMapping("/comparison")
    public Result<?> comparison(@AuthenticationPrincipal User user,
        @RequestParam LocalDate dateFrom,@RequestParam LocalDate dateTo,@RequestParam(required=false) UUID libraryId,
        @RequestParam(required=false) Integer floor,@RequestParam(required=false) String area,
        @RequestParam(required=false) LocalDate previousFrom,@RequestParam(required=false) LocalDate previousTo,
        @RequestParam(required=false) OnlineAnalytics.Metric metric,@RequestParam(required=false) OnlineAnalytics.Group groupBy,
        @RequestParam(required=false) OnlineAnalytics.Direction direction) {
        return Result.success(facade.comparison(user.getId(),new OnlineAnalytics.Query(dateFrom,dateTo,libraryId,floor,area),previousFrom,previousTo,metric,groupBy,direction));
    }
}
