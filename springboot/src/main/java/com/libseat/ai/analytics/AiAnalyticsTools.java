package com.libseat.ai.analytics;

import com.libseat.common.Messages;

import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;

import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Bounded facts only. Every compound answer uses one snapshot of the startup-selected source. */
@Service @RequiredArgsConstructor
public class AiAnalyticsTools {
    public enum Metric {
        ROOT_RESERVATIONS("rootReservationCount",null,null), CHECKIN_RATE("checkinRate","checkinNumerator","checkinDenominator"),
        NO_SHOW_RATE("noShowRate","noShowNumerator","noShowDenominator"), USAGE_MINUTES("usageMinutes",null,null),
        WAITLIST_CONVERSION_RATE("waitlistConversionRate","waitlistNumerator","waitlistDenominator"),
        CHECKED_IN_USERS("checkedInUserCount",null,null), USAGE_MINUTES_PER_CHECKED_IN_USER("usageMinutesPerCheckedInUser",null,null),
        ROOT_CANCELLATION_RATE("rootCancellationRate","rootCancellationNumerator","rootCancellationDenominator");
        public final String key,numerator,denominator;
        Metric(String key,String numerator,String denominator){this.key=key;this.numerator=numerator;this.denominator=denominator;}
    }
    public enum Group { TOTAL, LIBRARY }
    public enum Direction { ASC, DESC }
    public record Filters(String name,Integer page) {}
    public record Query(LocalDate dateFrom,LocalDate dateTo,UUID libraryId,Integer floor,String area,Metric metric,Group groupBy,Direction direction) {}
    public record Comparison(LocalDate dateFrom,LocalDate dateTo,LocalDate previousFrom,LocalDate previousTo,
            UUID libraryId,Integer floor,String area,Metric metric,Group groupBy,Direction direction) {}
    private final AiAnalyticsAccess access;
    private final Clock clock;
    private com.libseat.analytics.AnalyticsFacade facade;
    @org.springframework.beans.factory.annotation.Autowired public void setFacade(com.libseat.analytics.AnalyticsFacade facade){this.facade=facade;}
    public record Status() {}
    public record TrendQuery(LocalDate dateFrom,LocalDate dateTo,UUID libraryId,Integer floor,String area,Metric metric) {}
    public Map<String,Object> trends(UUID owner,TrendQuery q){var r=range(q.dateFrom(),q.dateTo());return facade.trends(owner,onlineQuery(r,q.libraryId(),q.floor(),q.area()),onlineMetric(q.metric()));}
    public Map<String,Object> reportV2(UUID owner,LocalDate monday,UUID library,Integer floor,String area){return facade.reportV2(owner,monday,library,floor,area);}
    public record ProcessQuery(LocalDate dateFrom,LocalDate dateTo,UUID libraryId,Integer floor,String area) {}
    public Map<String,Object> waitlistProcess(UUID owner,ProcessQuery q) {
        var r=range(q.dateFrom(),q.dateTo());return facade.waitlistProcess(owner,onlineQuery(r,q.libraryId(),q.floor(),q.area()));
    }

    public Map<String,Object> status(UUID owner,Status query){return facade.status(owner);}
    private com.libseat.analytics.online.OnlineAnalytics.Query onlineQuery(Range r,UUID library,Integer floor,String area){return new com.libseat.analytics.online.OnlineAnalytics.Query(r.from(),r.to(),library,floor,area);}
    private com.libseat.analytics.online.OnlineAnalytics.Metric onlineMetric(Metric m){return m==null?null:com.libseat.analytics.online.OnlineAnalytics.Metric.valueOf(m.name());}
    private com.libseat.analytics.online.OnlineAnalytics.Group onlineGroup(Group g){return g==null?null:com.libseat.analytics.online.OnlineAnalytics.Group.valueOf(g.name());}
    private com.libseat.analytics.online.OnlineAnalytics.Direction onlineDirection(Direction d){return d==null?null:com.libseat.analytics.online.OnlineAnalytics.Direction.valueOf(d.name());}
    private record Range(LocalDate from,LocalDate to) {}

    public Map<String,Object> filters(UUID owner,Filters q){return facade.toolFilters(owner,q.name(),q.page());}
    public Map<String,Object> query(UUID owner,Query q){var r=range(q.dateFrom(),q.dateTo());return facade.toolQuery(owner,onlineQuery(r,q.libraryId(),q.floor(),q.area()),onlineMetric(q.metric()),onlineGroup(q.groupBy()),onlineDirection(q.direction()));}
    public Map<String,Object> compare(UUID owner,Comparison q){var r=range(q.dateFrom(),q.dateTo());return facade.toolCompare(owner,onlineQuery(r,q.libraryId(),q.floor(),q.area()),q.previousFrom(),q.previousTo(),onlineMetric(q.metric()),onlineGroup(q.groupBy()),onlineDirection(q.direction()));}

    private Range range(LocalDate from,LocalDate to){
        if(from==null && to==null){var today=LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai")));return new Range(today.minusDays(7),today.minusDays(1));}
        require(from!=null && to!=null,Messages.text("aiAnalyticsTools.message6"));return new Range(from,to);
    }
    private static void require(boolean valid,String message){if(!valid)throw new BusinessException(ErrorCode.PARAM_INVALID,message);}
    /** Keep full evidence in UI/history, but don't spend model context on hundreds of batch IDs. */
    public static Object forModel(Object value){
        var json=new tools.jackson.databind.ObjectMapper();var tree=json.valueToTree(value);
        compact(tree);return tree;
    }
    private static void compact(tools.jackson.databind.JsonNode node){
        if(node instanceof tools.jackson.databind.node.ObjectNode object){
            object.remove(List.of("daily","buckets","partitions","publishedDates"));
            if("TREND".equals(object.path("kind").asString()))object.remove("period");
            for(String key:List.of("dates","spans","samples")){
                var list=object.get(key);if(list!=null && list.isArray() && list.size()>10){object.put(key+"Total",list.size());object.put(key+"Truncated",true);var shortList=object.putArray(key);for(int i=0;i<10;i++)shortList.add(list.get(i));}
            }
            var missing=object.get("missingDates");if(missing!=null && missing.isArray() && missing.size()>31){object.put("missingDateCount",missing.size());var days=object.putArray("missingDates");for(int i=0;i<31;i++)days.add(missing.get(i));}
            object.propertyStream().forEach(e -> compact(e.getValue()));
        } else if(node.isArray())node.forEach(AiAnalyticsTools::compact);
    }
}
