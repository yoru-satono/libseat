package com.libseat.service;

import com.libseat.common.Messages;

import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AnalyticsService {
    private final ObjectProvider<DataSource> source;
    private final ObjectProvider<PlatformTransactionManager> manager;
    private static final String[] COUNTS = {"root_reservation_count", "checked_root_count", "no_show_root_count",
        "active_root_count", "cancelled_root_count", "usage_seconds", "converted_waitlist_count", "expired_waitlist_count", "pending_waitlist_count"};

    public AnalyticsService(@Qualifier("analyticsDataSource") ObjectProvider<DataSource> source,
            @Qualifier("analyticsTransactionManager") ObjectProvider<PlatformTransactionManager> manager) {
        this.source = source; this.manager = manager;
    }

    public Map<String,Object> readSnapshot(Function<JdbcTemplate,Map<String,Object>> action) {
        DataSource data = source.getIfAvailable();
        PlatformTransactionManager tx = manager.getIfAvailable();
        if (data == null || tx == null) throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, Messages.message("analyticsService.message"));
        try {
            TransactionTemplate template = new TransactionTemplate(tx);
            template.setReadOnly(true);
            template.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            template.setTimeout(10);
            return template.execute(status -> {
                Map<String,Object> result=action.apply(new JdbcTemplate(data));
                result.replaceAll((key,value) -> jsonValue(value));
                return result;
            });
        } catch (BusinessException ex) { throw ex; }
        catch (RuntimeException ex) { throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, Messages.message("analyticsService.message2")); }
    }

    private static Object jsonValue(Object value) {
        if (value instanceof java.sql.Date day) return day.toLocalDate().toString();
        if (value instanceof java.sql.Timestamp time) return time.toInstant().toString();
        if (value instanceof Map<?,?> map) {
            Map<String,Object> result=new LinkedHashMap<>();
            map.forEach((key,item) -> result.put(key.toString(),jsonValue(item)));
            return result;
        }
        if (value instanceof List<?> list) return list.stream().map(AnalyticsService::jsonValue).toList();
        return value;
    }

    public Map<String,Object> filters() {
        return readSnapshot(jdbc -> {
            Map<String,Object> result = new LinkedHashMap<>();
            result.put("libraries", jdbc.queryForList("select distinct l.library_id as id,l.name from dim.library l join ads.library_dashboard d using(library_id) order by l.name,l.library_id"));
            result.put("locations", jdbc.queryForList("select distinct library_id as \"libraryId\",floor,area from dws.library_day order by library_id,floor,area"));
            return result;
        });
    }

    public static void validate(LocalDate from, LocalDate to, Integer floor, String area) {
        if (from == null || to == null || ChronoUnit.DAYS.between(from,to) < 0 || ChronoUnit.DAYS.between(from,to) >= 366
                || (floor != null && (floor < Short.MIN_VALUE || floor > Short.MAX_VALUE))
                || (area != null && !Set.of("QUIET","DISCUSSION","COMPUTER").contains(area)))
            throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("analyticsService.message3"));
    }

    public Map<String,Object> dashboard(LocalDate from, LocalDate to, UUID library, Integer floor, String area) {
        validate(from,to,floor,area);
        return readSnapshot(jdbc -> {
            if (library != null && jdbc.queryForObject("select count(*) from dim.library where library_id=?",Long.class,library) == 0)
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,Messages.message("analyticsService.message4"));
            List<Object> args = new ArrayList<>(List.of(from,to));
            StringBuilder where = new StringBuilder(" where business_date between ? and ?");
            if (library != null) { where.append(" and library_id=?"); args.add(library); }
            if (floor != null) { where.append(" and floor=?"); args.add(floor); }
            if (area != null) { where.append(" and area=?"); args.add(area); }
            StringJoiner fields = new StringJoiner(",");
            for (String c : COUNTS) fields.add("coalesce(sum("+c+"),0)::bigint as "+c);
            List<Map<String,Object>> raw = jdbc.queryForList("select business_date,"+fields+" from dws.library_day"+where+" group by business_date order by business_date",args.toArray());
            Map<String,Map<String,Object>> byDay = new HashMap<>();
            for (Map<String,Object> row : raw) byDay.put(row.get("business_date").toString(),row);
            List<Map<String,Object>> partitions = jdbc.queryForList("select business_date as \"businessDate\",run_id as \"modelRunId\",input_run_id as \"inputRunId\",as_of as \"asOf\",quality_status as quality,generated_at as \"generatedAt\" from meta.analytics_partitions where business_date between ? and ? order by business_date",from,to);
            Set<String> published = new HashSet<>();
            for (Map<String,Object> p : partitions) published.add(p.get("businessDate").toString());
            List<String> missing = new ArrayList<>(); List<Map<String,Object>> daily = new ArrayList<>();
            Map<String,Object> total = new HashMap<>();
            for (String c : COUNTS) total.put(c,0L);
            for (LocalDate day=from; !day.isAfter(to); day=day.plusDays(1)) {
                Map<String,Object> value = new LinkedHashMap<>(); value.put("businessDate",day.toString());
                boolean present=published.contains(day.toString()); value.put("published",present);
                if (present) {
                    Map<String,Object> row=byDay.getOrDefault(day.toString(),Map.of());
                    value.putAll(metrics(row));
                    for (String c : COUNTS) total.put(c,number(total,c)+number(row,c));
                } else { missing.add(day.toString()); }
                daily.add(value);
            }
            List<Map<String,Object>> rawHours=jdbc.queryForList("select business_date as \"businessDate\",hour,sum(usage_seconds)::bigint as \"usageSeconds\" from dws.library_hour"+where+" group by business_date,hour order by business_date,hour",args.toArray());
            Map<String,Long> hourValues=new HashMap<>();
            for (Map<String,Object> h : rawHours) hourValues.put(h.get("businessDate")+":"+h.get("hour"),((Number)h.get("usageSeconds")).longValue());
            List<Map<String,Object>> hours=new ArrayList<>();
            for (Map<String,Object> day : daily) for (int h=0;h<24;h++) {
                Map<String,Object> cell=new LinkedHashMap<>(); cell.put("businessDate",day.get("businessDate")); cell.put("hour",h);
                cell.put("usageSeconds",Boolean.TRUE.equals(day.get("published")) ? hourValues.getOrDefault(day.get("businessDate")+":"+h,0L) : null);
                hours.add(cell);
            }
            Map<String,Object> result=new LinkedHashMap<>();
            result.put("summary",partitions.isEmpty() ? null : metrics(total)); result.put("daily",daily); result.put("hours",hours);
            result.put("partitions",partitions); result.put("missingDates",missing);
            result.put("coverage",partitions.isEmpty()?"NONE":missing.isEmpty()?"COMPLETE":"PARTIAL");
            result.put("quality",partitions.isEmpty()?null:partitions.stream().anyMatch(p -> "WARN".equals(p.get("quality")))?"WARN":"PASS");
            result.put("recentRuns",jdbc.queryForList("select workflow_id as \"workflowId\",mode,status,date_from as \"dateFrom\",date_to as \"dateTo\",started_at as \"startedAt\",finished_at as \"finishedAt\",error_phase as \"errorPhase\",error_type as \"errorType\" from meta.analytics_workflows order by started_at desc limit 5"));
            return result;
        });
    }

    private static long number(Map<String,Object> row,String key) { return ((Number)row.getOrDefault(key,0L)).longValue(); }
    private static BigDecimal ratio(long numerator,long denominator) { return denominator == 0 ? null : BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(denominator),8,RoundingMode.HALF_UP); }
    public static Map<String,Object> metrics(Map<String,Object> row) {
        long checked=number(row,"checked_root_count"), noShow=number(row,"no_show_root_count"), converted=number(row,"converted_waitlist_count"), expired=number(row,"expired_waitlist_count");
        Map<String,Object> out=new LinkedHashMap<>();
        for (String c : COUNTS) {
            String[] words=c.split("_"); StringBuilder key=new StringBuilder(words[0]);
            for (int i=1;i<words.length;i++) key.append(Character.toUpperCase(words[i].charAt(0))).append(words[i].substring(1));
            out.put(key.toString(),number(row,c));
        }
        out.put("usageMinutes",BigDecimal.valueOf(number(row,"usage_seconds")).divide(BigDecimal.valueOf(60),8,RoundingMode.HALF_UP));
        out.put("checkinNumerator",checked); out.put("checkinDenominator",checked+noShow); out.put("checkinRate",ratio(checked,checked+noShow));
        out.put("noShowNumerator",noShow); out.put("noShowDenominator",checked+noShow); out.put("noShowRate",ratio(noShow,checked+noShow));
        out.put("waitlistNumerator",converted); out.put("waitlistDenominator",converted+expired); out.put("waitlistConversionRate",ratio(converted,converted+expired));
        return out;
    }
}
