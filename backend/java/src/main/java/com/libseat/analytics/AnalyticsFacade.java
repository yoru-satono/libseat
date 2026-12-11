package com.libseat.analytics;

import com.libseat.analytics.online.*;
import static com.libseat.analytics.online.OnlineAnalytics.*;
import com.libseat.ai.analytics.*;

import com.libseat.common.*;
import com.libseat.exception.BusinessException;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** One business source for HTTP, tools and report snapshots. Never fail over. */
@Service
public class AnalyticsFacade {

    private final ObjectProvider<OnlineAnalyticsService> online;

    private final AiAnalyticsAccess access;
    private final boolean enabled;

    private final ObjectMapper json=new ObjectMapper();
    public AnalyticsFacade(ObjectProvider<OnlineAnalyticsService> online,AiAnalyticsAccess access,Environment environment) {
        this.online=online;this.access=access;enabled=environment.getProperty("analytics.enabled",Boolean.class,false);
    }
    public boolean enabled(){return enabled;}
    private OnlineAnalyticsService kernel(){
        if(!enabled)throw failure("ANALYTICS_DISABLED");
        var service=online.getIfAvailable();if(service==null)throw failure("ANALYTICS_UNAVAILABLE");return service;
    }
    private static BusinessException failure(String reason){return new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,Messages.message("error.C0002"),reason,Map.of());}
    public Object filters(UUID owner){access.requireAdmin(owner);return kernel().filters(owner);}
    public Object dashboard(UUID owner,Query q,boolean hours){access.requireAdmin(owner);return kernel().dashboard(owner,q,hours);}
    public Map<String,Object> waitlistProcess(UUID owner,Query q) {
        access.requireAdmin(owner);
        var out=asMap(kernel().waitlistProcess(owner,q));out.put("kind","WAITLIST_PROCESS");return out;
    }
    private OnlineAnalyticsService onlineOnly(UUID owner){access.requireAdmin(owner);return kernel();}
    public Records reservationRecords(UUID owner,Query q,ReservationCohort cohort,int page,int size){return onlineOnly(owner).reservationRecords(owner,q,cohort,page,size);}
    public Records waitlistRecords(UUID owner,Query q,WaitlistCohort cohort,String state,String reason,String source,int page,int size){return onlineOnly(owner).waitlistRecords(owner,q,cohort,state,reason,source,page,size);}
    public Events waitlistEvents(UUID owner,UUID id,int page,int size){return onlineOnly(owner).waitlistEvents(owner,id,page,size);}
    public Map<String,Object> trends(UUID owner,Query q,Metric metric){return asMap(onlineOnly(owner).trends(owner,q,metric));}
    public Map<String,Object> reportV2(UUID owner,LocalDate monday,UUID library,Integer floor,String area){return onlineOnly(owner).reportV2(owner,monday,library,floor,area);}
    public Object viewComparison(UUID owner,Query q,LocalDate from,LocalDate to,Metric metric,Group group,Direction direction,boolean compare,boolean exclude) {
        var service=onlineOnly(owner);return compare?service.compare(owner,q,from,to,metric,group,direction,exclude):service.query(owner,q,metric,group,direction,exclude);
    }
    public Object comparison(UUID owner,Query q,LocalDate from,LocalDate to,Metric metric,Group group,Direction direction){return onlineOnly(owner).compare(owner,q,from,to,metric,group,direction);}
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

    public Map<String,Object> status(UUID owner){
        access.requireAdmin(owner);
        if(!enabled)return map("kind","STATUS","mode","online","enabled",false,"available",false,"reason","ANALYTICS_DISABLED");
        try {kernel().probe(owner);return map("kind","STATUS","mode","online","enabled",true,"available",true,"reason",null);}
        catch(BusinessException error){access.requireAdmin(owner);if(!error.getErrorCode().getCode().startsWith("C"))throw error;
            return map("kind","STATUS","mode","online","enabled",true,"available",false,"reason",error.getReason()==null?"ANALYTICS_UNAVAILABLE":error.getReason());}
    }
    @SuppressWarnings("unchecked") private Map<String,Object> asMap(Object value){return new LinkedHashMap<>(json.convertValue(value,Map.class));}
    private static Map<String,Object> map(Object... args){var out=new LinkedHashMap<String,Object>();for(int i=0;i<args.length;i+=2)out.put(args[i].toString(),args[i+1]);return out;}
}
