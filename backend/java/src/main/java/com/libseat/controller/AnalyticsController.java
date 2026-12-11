package com.libseat.controller;

import com.libseat.common.Result;
import com.libseat.analytics.online.OnlineAnalytics;
import com.libseat.persistence.model.UserRow;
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
    public Result<?> filters(@AuthenticationPrincipal UserRow user) { return Result.success(facade.filters(user.getId())); }

    @GetMapping("/dashboard")
    public Result<?> dashboard(@AuthenticationPrincipal UserRow user,
            @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required=false) UUID libraryId,@RequestParam(required=false) Integer floor,
            @RequestParam(required=false) String area,@RequestParam(defaultValue="false") boolean includeHours,@RequestParam(defaultValue="DAY") OnlineAnalytics.Granularity granularity) {
        return Result.success(facade.dashboard(user.getId(),new OnlineAnalytics.Query(dateFrom,dateTo,libraryId,floor,area,granularity),includeHours));
    }
    @GetMapping("/waitlist-process")
    public Result<?> waitlistProcess(@AuthenticationPrincipal UserRow user,
        @RequestParam LocalDate dateFrom,@RequestParam LocalDate dateTo,@RequestParam(required=false) UUID libraryId,
        @RequestParam(required=false) Integer floor,@RequestParam(required=false) String area) {
        return Result.success(facade.waitlistProcess(user.getId(),new OnlineAnalytics.Query(dateFrom,dateTo,libraryId,floor,area)));
    }
    @GetMapping("/comparison")
    public Result<?> comparison(@AuthenticationPrincipal UserRow user,
        @RequestParam LocalDate dateFrom,@RequestParam LocalDate dateTo,@RequestParam(required=false) UUID libraryId,
        @RequestParam(required=false) Integer floor,@RequestParam(required=false) String area,
        @RequestParam(required=false) LocalDate previousFrom,@RequestParam(required=false) LocalDate previousTo,
        @RequestParam(required=false) OnlineAnalytics.Metric metric,@RequestParam(required=false) OnlineAnalytics.Group groupBy,
        @RequestParam(required=false) OnlineAnalytics.Direction direction,@RequestParam(defaultValue="DAY") OnlineAnalytics.Granularity granularity,
        @RequestParam(defaultValue="true") boolean compare,@RequestParam(defaultValue="false") boolean excludeSmallSamples) {
        return Result.success(facade.viewComparison(user.getId(),new OnlineAnalytics.Query(dateFrom,dateTo,libraryId,floor,area,granularity),previousFrom,previousTo,metric,groupBy,direction,compare,excludeSmallSamples));
    }
    @GetMapping("/reservation-records")
    public Result<?> reservationRecords(@AuthenticationPrincipal UserRow user,@RequestParam LocalDate dateFrom,@RequestParam LocalDate dateTo,
        @RequestParam(required=false) UUID libraryId,@RequestParam(required=false) Integer floor,@RequestParam(required=false) String area,
        @RequestParam(defaultValue="ALL") OnlineAnalytics.ReservationCohort cohort,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize) {
        return Result.success(facade.reservationRecords(user.getId(),new OnlineAnalytics.Query(dateFrom,dateTo,libraryId,floor,area),cohort,page,pageSize));
    }
    @GetMapping("/waitlist-records")
    public Result<?> waitlistRecords(@AuthenticationPrincipal UserRow user,@RequestParam LocalDate dateFrom,@RequestParam LocalDate dateTo,
        @RequestParam(required=false) UUID libraryId,@RequestParam(required=false) Integer floor,@RequestParam(required=false) String area,
        @RequestParam(defaultValue="ALL") OnlineAnalytics.WaitlistCohort cohort,@RequestParam(required=false) String state,
        @RequestParam(required=false) String reason,@RequestParam(required=false) String conversionSource,
        @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize) {
        return Result.success(facade.waitlistRecords(user.getId(),new OnlineAnalytics.Query(dateFrom,dateTo,libraryId,floor,area),cohort,state,reason,conversionSource,page,pageSize));
    }
    @GetMapping("/waitlist-records/{id}/events")
    public Result<?> waitlistEvents(@AuthenticationPrincipal UserRow user,@PathVariable UUID id,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="100") int pageSize) {
        return Result.success(facade.waitlistEvents(user.getId(),id,page,pageSize));
    }

}
