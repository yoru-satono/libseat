package com.libseat.analytics.online;

import com.libseat.common.ErrorCode;
import com.libseat.common.Messages;
import com.libseat.exception.BusinessException;
import java.math.*;
import java.time.*;
import java.util.*;

/** Shared online facts for HTTP, AI tools and persisted reports. */
public final class OnlineAnalytics {
    private OnlineAnalytics() {}
    public enum Metric { ROOT_RESERVATIONS, CHECKIN_RATE, NO_SHOW_RATE, USAGE_MINUTES, WAITLIST_CONVERSION_RATE, CHECKED_IN_USERS, USAGE_MINUTES_PER_CHECKED_IN_USER, ROOT_CANCELLATION_RATE }
    public enum Granularity { DAY, WEEK, MONTH }
    public enum ReservationCohort { ALL, CHECKED, NO_SHOW, CANCELLED, ACTIVE, DETERMINED }
    public enum WaitlistCohort { ALL, COMPLETE, INCOMPLETE, TERMINATED, NOTIFIED_TERMINATED, NOTIFIED_CONVERTED, PENDING_NOTIFIED, CONVERTED, EXPIRED, PENDING }
    public enum Group { TOTAL, LIBRARY }
    public enum Direction { ASC, DESC }
    public enum PeriodStatus { COMPLETE, IN_PROGRESS }
    public enum DataStatus { EMPTY, HAS_RECORDS }
    public record Query(LocalDate dateFrom, LocalDate dateTo, UUID libraryId, Integer floor, String area, Granularity granularity) {
        public Query(LocalDate from,LocalDate to,UUID library,Integer floor,String area) { this(from,to,library,floor,area,Granularity.DAY); }
        public Query { if(granularity==null)granularity=Granularity.DAY; }
    }
    public record Filter(UUID libraryId, String libraryName, Integer floor, String area) {}
    public record Metadata(String contractVersion, String metricVersion, String source, String timezone, Instant asOf, Instant queriedAt) {}
    public record Issue(String code, long count) {}
    public record Quality(String status, List<Issue> issues) { public Quality { issues=List.copyOf(issues); } }
    public record Counts(long roots, long checked, long noShow, long active, long cancelled,
                         long seconds, long converted, long expired, long pending) {
        public static Counts zero() { return new Counts(0,0,0,0,0,0,0,0,0); }
        public Counts plus(Counts b) {
            return new Counts(safe(roots+b.roots),safe(checked+b.checked),safe(noShow+b.noShow),safe(active+b.active),
                safe(cancelled+b.cancelled),safe(seconds+b.seconds),safe(converted+b.converted),safe(expired+b.expired),safe(pending+b.pending));
        }
        public Metrics metrics() { return metrics(0); }
        public Metrics metrics(long users) {
            return new Metrics(safe(roots),safe(checked),safe(noShow),safe(active),safe(cancelled),safe(seconds),
                divide(seconds,60),safe(converted),safe(expired),safe(pending),checked,safe(checked+noShow),divide(checked,checked+noShow),
                noShow,checked+noShow,divide(noShow,checked+noShow),converted,safe(converted+expired),divide(converted,converted+expired),safe(users),users==0?null:BigDecimal.valueOf(seconds).divide(BigDecimal.valueOf(users).multiply(BigDecimal.valueOf(60)),8,RoundingMode.HALF_UP),cancelled,roots,divide(cancelled,roots));
        }
    }
    public record Metrics(long rootReservationCount, long checkedRootCount, long noShowRootCount, long activeRootCount,
        long cancelledRootCount, long usageSeconds, BigDecimal usageMinutes, long convertedWaitlistCount,
        long expiredWaitlistCount, long pendingWaitlistCount, long checkinNumerator, long checkinDenominator,
        BigDecimal checkinRate, long noShowNumerator, long noShowDenominator, BigDecimal noShowRate,
        long waitlistNumerator, long waitlistDenominator, BigDecimal waitlistConversionRate, long checkedInUserCount, BigDecimal usageMinutesPerCheckedInUser,
        long rootCancellationNumerator, long rootCancellationDenominator, BigDecimal rootCancellationRate) {
        public BigDecimal value(Metric m) { return switch(m) {
            case ROOT_RESERVATIONS -> BigDecimal.valueOf(rootReservationCount);
            case CHECKIN_RATE -> checkinRate; case NO_SHOW_RATE -> noShowRate;
            case CHECKED_IN_USERS -> BigDecimal.valueOf(checkedInUserCount);
            case USAGE_MINUTES_PER_CHECKED_IN_USER -> usageMinutesPerCheckedInUser;
            case ROOT_CANCELLATION_RATE -> rootCancellationRate;
            case USAGE_MINUTES -> usageMinutes; case WAITLIST_CONVERSION_RATE -> waitlistConversionRate;
        }; }
        public Long numerator(Metric m) { return switch(m) {
            case CHECKIN_RATE -> checkinNumerator; case NO_SHOW_RATE -> noShowNumerator;
            case ROOT_CANCELLATION_RATE -> rootCancellationNumerator;
            case WAITLIST_CONVERSION_RATE -> waitlistNumerator; default -> null;
        }; }
        public Long denominator(Metric m) { return switch(m) {
            case CHECKIN_RATE, NO_SHOW_RATE -> checkinDenominator;
            case ROOT_CANCELLATION_RATE -> rootCancellationDenominator;
            case WAITLIST_CONVERSION_RATE -> waitlistDenominator; case USAGE_MINUTES_PER_CHECKED_IN_USER -> checkedInUserCount; default -> null;
        }; }
    }
    public record ProcessCoverage(Instant collectionStartedAt, long completeCount, long incompleteCount, String status, List<String> reasonCodes) {}
    public record ReasonCount(String reason,long count) {}
    public record ConversionSources(long waitlistConfirm,long reservationMatch) {}
    public record NotifiedConversion(long numerator,long denominator,BigDecimal rate,ConversionSources sources) {}
    public record WaitingDuration(BigDecimal averageMinutes,long sampleCount) {}
    public record WaitlistProcess(Metadata metadata,Filter filter,LocalDate dateFrom,LocalDate dateTo,PeriodStatus periodStatus,
        ProcessCoverage coverage,List<ReasonCount> terminalReasons,NotifiedConversion notifiedConversion,long pendingNotifiedCount,
        WaitingDuration creationToTermination,WaitingDuration creationToConversion) {}
    public record Day(LocalDate businessDate, PeriodStatus periodStatus, DataStatus dataStatus, Metrics metrics) {}
    public record Bucket(LocalDate dateFrom,LocalDate dateTo,PeriodStatus periodStatus,DataStatus dataStatus,Metrics metrics) {}
    public record Period(LocalDate dateFrom, LocalDate dateTo, PeriodStatus periodStatus, DataStatus dataStatus,
                         Quality quality, Metrics summary, List<Day> daily, Granularity granularity,List<Bucket> buckets) { public Period { daily=List.copyOf(daily); buckets=List.copyOf(buckets); } }
    public record Records(Metadata metadata,Filter filter,LocalDate dateFrom,LocalDate dateTo,long total,int page,int pageSize,List<Map<String,Object>> items) {}
    public record Events(Metadata metadata,UUID waitlistId,boolean complete,long total,int page,int pageSize,List<Map<String,Object>> items) {}
    public record Hour(LocalDate businessDate, int hour, long usageSeconds) {}
    public record Dashboard(Metadata metadata, Filter filter, Period period, List<Hour> hours) { public Dashboard { hours=List.copyOf(hours); } }
    public record Change(BigDecimal delta, BigDecimal percentagePoints, BigDecimal relativeChange, String reasonCode) {}
    public record RankingItem(int rank, UUID libraryId, String libraryName, BigDecimal value, Long numerator,
                              Long denominator, boolean smallSample, BigDecimal previousValue, Change change) {}
    public record Comparison(Metadata metadata, Filter filter, Period current, Period previous, boolean comparable,
        String comparisonReason, Map<Metric,Change> changes, List<RankingItem> ranking, int excludedLibraries, int totalLibraries) {
        public Comparison { changes=Collections.unmodifiableMap(new EnumMap<>(changes)); ranking=List.copyOf(ranking); }
    }
    public record Library(UUID id, String name) {}
    public record Location(UUID libraryId, int floor, String area) {}
    public record Filters(List<Library> libraries, List<Location> locations) {
        public Filters { libraries=List.copyOf(libraries); locations=List.copyOf(locations); }
    }
    public static Change change(Metrics current, Metrics previous, Metric metric) {
        var a=current.value(metric); var b=previous.value(metric);
        if(a==null || b==null) return new Change(null,null,null,"ZERO_DENOMINATOR");
        var delta=a.subtract(b);
        return new Change(delta,current.numerator(metric)==null?null:delta.multiply(BigDecimal.valueOf(100)),
            b.signum()==0?null:delta.divide(b,8,RoundingMode.HALF_UP),b.signum()==0?"ZERO_BASELINE":null);
    }
    static BigDecimal divide(long n,long d) { return d==0?null:BigDecimal.valueOf(n).divide(BigDecimal.valueOf(d),8,RoundingMode.HALF_UP); }
    static long safe(long n) { if(n<0 || n>9_007_199_254_740_991L) throw failure("ANALYTICS_NUMERIC_OVERFLOW"); return n; }
    static BusinessException failure(String reason) {
        return new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,Messages.message("error.C0002"),reason,Map.of());
    }
}
