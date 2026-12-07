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
    public Object dashboard(UUID owner,Query q,boolean hours){access.requireAdmin(owner);return onlineMode?kernel().dashboard(owner,q,hours):legacy.dashboard(q.dateFrom(),q.dateTo(),q.libraryId(),q.floor(),q.area());}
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
        out.put("queriedAt",result.metadata().queriedAt().toString());return out;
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
