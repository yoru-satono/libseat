package com.libseat.analytics;

import com.libseat.analytics.online.*;
import static com.libseat.analytics.online.OnlineAnalytics.*;
import com.libseat.ai.analytics.*;
import com.libseat.service.AnalyticsService;
import com.libseat.common.*;
import com.libseat.exception.BusinessException;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** One startup-selected source for HTTP, tools and report snapshots. Never fail over. */
@Service
public class AnalyticsFacade {
    private final AnalyticsService legacy;
    private final ObjectProvider<OnlineAnalyticsService> online;
    private final ObjectProvider<AiAnalyticsTools> tools;
    private final AiAnalyticsAccess access;
    private final boolean enabled;
    private final boolean onlineMode;
    private final ObjectMapper json=new ObjectMapper();
    public AnalyticsFacade(AnalyticsService legacy,ObjectProvider<OnlineAnalyticsService> online,ObjectProvider<AiAnalyticsTools> tools,
        AiAnalyticsAccess access,Environment environment) {
        this.legacy=legacy;this.online=online;this.tools=tools;this.access=access;
        enabled=environment.getProperty("analytics.enabled",Boolean.class,false);
        onlineMode=environment.getProperty("analytics.mode","offline").equals("online");
    }
    public boolean isOnline(){return onlineMode;}
    public boolean enabled(){return enabled;}
    private OnlineAnalyticsService kernel(){
        if(!enabled)throw failure("ANALYTICS_DISABLED");
        var service=online.getIfAvailable();if(service==null)throw failure("ANALYTICS_UNAVAILABLE");return service;
    }
    private static BusinessException failure(String reason){return new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,Messages.message("error.C0002"),reason,Map.of());}
    public Object filters(UUID owner){access.requireAdmin(owner);return onlineMode?kernel().filters(owner):legacy.filters();}
    public Object dashboard(UUID owner,Query q,boolean hours){access.requireAdmin(owner);if(!onlineMode && q.granularity()!=Granularity.DAY)onlineOnly(owner);return onlineMode?kernel().dashboard(owner,q,hours):legacy.dashboard(q.dateFrom(),q.dateTo(),q.libraryId(),q.floor(),q.area());}
    public Map<String,Object> waitlistProcess(UUID owner,Query q) {
        access.requireAdmin(owner); if(!onlineMode)throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,Messages.text("online.only"),"ANALYTICS_ONLINE_ONLY",Map.of());
        var out=asMap(kernel().waitlistProcess(owner,q));out.put("kind","WAITLIST_PROCESS");return out;
    }
    private OnlineAnalyticsService onlineOnly(UUID owner) {
        access.requireAdmin(owner);if(!onlineMode)throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,Messages.text("online.only"),"ANALYTICS_ONLINE_ONLY",Map.of());return kernel();
    }
    public Records reservationRecords(UUID owner,Query q,ReservationCohort cohort,int page,int size){return onlineOnly(owner).reservationRecords(owner,q,cohort,page,size);}
    public Records waitlistRecords(UUID owner,Query q,WaitlistCohort cohort,String state,String reason,String source,int page,int size){return onlineOnly(owner).waitlistRecords(owner,q,cohort,state,reason,source,page,size);}
    public Events waitlistEvents(UUID owner,UUID id,int page,int size){return onlineOnly(owner).waitlistEvents(owner,id,page,size);}
    public Map<String,Object> trends(UUID owner,Query q,Metric metric){return asMap(onlineOnly(owner).trends(owner,q,metric));}
    public Map<String,Object> reportV2(UUID owner,LocalDate monday,UUID library,Integer floor,String area){return onlineOnly(owner).reportV2(owner,monday,library,floor,area);}
    public Object viewComparison(UUID owner,Query q,LocalDate from,LocalDate to,Metric metric,Group group,Direction direction,boolean compare,boolean exclude) {
        if(!onlineMode){if(!compare || exclude || q.granularity()!=Granularity.DAY)onlineOnly(owner);return comparison(owner,q,from,to,metric,group,direction);}
        var service=onlineOnly(owner);return compare?service.compare(owner,q,from,to,metric,group,direction,exclude):service.query(owner,q,metric,group,direction,exclude);
    }
    public Object comparison(UUID owner,Query q,LocalDate from,LocalDate to,Metric metric,Group group,Direction direction){
        access.requireAdmin(owner);
        if(onlineMode)return kernel().compare(owner,q,from,to,metric,group,direction);
        return tools.getObject().compare(owner,new AiAnalyticsTools.Comparison(q.dateFrom(),q.dateTo(),from,to,q.libraryId(),q.floor(),q.area(),
            metric==null?null:AiAnalyticsTools.Metric.valueOf(metric.name()),group==null?null:AiAnalyticsTools.Group.valueOf(group.name()),direction==null?null:AiAnalyticsTools.Direction.valueOf(direction.name())));
    }
    public Map<String,Object> toolFilters(UUID owner,String name,Integer page){
        var values=kernel().filters(owner);int p=page==null?1:page;
        if(p<1 || p>1000)throw new BusinessException(ErrorCode.PARAM_INVALID);
        String search=name==null?"":name.strip().toLowerCase(Locale.ROOT);
        var all=values.libraries().stream().filter(l->l.name().toLowerCase(Locale.ROOT).contains(search)).toList();
        var items=all.stream().skip((p-1L)*20).limit(20).toList();var ids=items.stream().map(Library::id).toList();
        return map("items",items,"total",all.size(),"page",p,"pageSize",20,"locations",values.locations().stream().filter(l->ids.contains(l.libraryId())).toList());
    }
    public Map<String,Object> toolQuery(UUID owner,Query q,Metric metric,Group group,Direction direction){
        return toolResult(kernel().query(owner,q,metric,group,direction),metric,group,direction);
    }
    public Map<String,Object> toolCompare(UUID owner,Query q,LocalDate from,LocalDate to,Metric metric,Group group,Direction direction){
        return toolResult(kernel().compare(owner,q,from,to,metric,group,direction),metric,group,direction);
    }
    private Map<String,Object> toolResult(Comparison result,Metric metric,Group group,Direction direction){
        var out=asMap(result);out.put("kind",result.previous()==null?"METRICS":"COMPARISON");
        var m=metric==null?Metric.ROOT_RESERVATIONS:metric;
        out.put("metric",m.name());out.put("groupBy",group==null?"TOTAL":group.name());out.put("direction",direction==null?"DESC":direction.name());
        out.put("change",result.changes().get(m));out.put("queriedAt",result.metadata().queriedAt().toString());return out;
    }
    public Map<String,Object> report(UUID owner,LocalDate monday,UUID library,Integer floor,String area){
        var result=kernel().report(owner,monday,library,floor,area);var out=asMap(result);
        // weekly-online-v1 freezes the original five metrics and metric version.
        projectWeekly(out);
        out.put("queriedAt",result.metadata().queriedAt().toString());return out;
    }
    private static final Set<String> WEEKLY_FIELDS=Set.of("rootReservationCount","checkedRootCount","noShowRootCount","activeRootCount",
        "cancelledRootCount","usageSeconds","usageMinutes","convertedWaitlistCount","expiredWaitlistCount","pendingWaitlistCount",
        "checkinNumerator","checkinDenominator","checkinRate","noShowNumerator","noShowDenominator","noShowRate",
        "waitlistNumerator","waitlistDenominator","waitlistConversionRate");
    @SuppressWarnings("unchecked") private void projectWeekly(Map<String,Object> evidence) {
        ((Map<String,Object>)evidence.get("metadata")).put("metricVersion","1.0");
        ((Map<String,Object>)evidence.get("changes")).keySet().retainAll(AiAnalyticsTools.WEEKLY_METRICS.stream().map(Enum::name).toList());
        for(String key:List.of("current","previous")) {
            var period=(Map<String,Object>)evidence.get(key);
            period.remove("granularity");period.remove("buckets");
            ((Map<String,Object>)period.get("summary")).keySet().retainAll(WEEKLY_FIELDS);
            for(var item:(List<Map<String,Object>>)period.get("daily"))
                ((Map<String,Object>)item.get("metrics")).keySet().retainAll(WEEKLY_FIELDS);
        }
    }
    public Map<String,Object> status(UUID owner){
        access.requireAdmin(owner);
        if(!enabled)return map("kind","STATUS","mode",onlineMode?"online":"offline","enabled",false,"available",false,"reason","ANALYTICS_DISABLED");
        try {if(onlineMode)kernel().probe(owner);else legacy.filters();return map("kind","STATUS","mode",onlineMode?"online":"offline","enabled",true,"available",true,"reason",null);}
        catch(BusinessException error){access.requireAdmin(owner);if(!error.getErrorCode().getCode().startsWith("C"))throw error;
            return map("kind","STATUS","mode",onlineMode?"online":"offline","enabled",true,"available",false,"reason",error.getReason()==null?"ANALYTICS_UNAVAILABLE":error.getReason());}
    }
    @SuppressWarnings("unchecked") private Map<String,Object> asMap(Object value){return new LinkedHashMap<>(json.convertValue(value,Map.class));}
    private static Map<String,Object> map(Object... args){var out=new LinkedHashMap<String,Object>();for(int i=0;i<args.length;i+=2)out.put(args[i].toString(),args[i+1]);return out;}
}
