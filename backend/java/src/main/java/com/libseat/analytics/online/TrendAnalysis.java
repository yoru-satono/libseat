package com.libseat.analytics.online;

import static com.libseat.analytics.online.OnlineAnalytics.*;
import com.libseat.common.Messages;
import java.math.*;
import java.time.*;
import java.util.*;
import tools.jackson.databind.JsonNode;

/** Deterministic daily facts. Never aggregates daily distinct users or infers causes. */
public final class TrendAnalysis {
    public static final String VERSION="trend-v1";
    public record Observation(LocalDate date,BigDecimal value,Long numerator,Long denominator,boolean smallSample) {}
    public record Span(Observation start,Observation end,int pointCount,BigDecimal delta,BigDecimal percentagePoints,BigDecimal relativeChange,String reasonCode) {}
    public record Fact(String id,String type,BigDecimal value,List<LocalDate> dates,List<Span> spans,List<Observation> samples,String text) {}
    public record Result(String kind,String trendVersion,Metadata metadata,Filter filter,Metric metric,OnlineAnalytics.Period period,
        LocalDate dateFrom,LocalDate dateTo,PeriodStatus periodStatus,DataStatus dataStatus,Quality quality,int smallSampleThreshold,int validSampleCount,List<LocalDate> excludedDates,List<String> reasonCodes,List<Fact> facts) {}
    private TrendAnalysis() {}
    public static Result compute(Metadata metadata,Filter filter,OnlineAnalytics.Period period,Metric metric,int threshold) {
        var excluded=period.daily().stream().filter(d->d.periodStatus()==PeriodStatus.IN_PROGRESS).map(Day::businessDate).toList();
        var points=new ArrayList<Observation>(); boolean records=false;
        for(var day:period.daily())if(day.periodStatus()==PeriodStatus.COMPLETE) {
            if(day.dataStatus()==DataStatus.HAS_RECORDS)records=true;
            var m=day.metrics();var value=m.value(metric);Long denominator=m.denominator(metric);
            if(value!=null)points.add(new Observation(day.businessDate(),value,m.numerator(metric),denominator,denominator!=null && denominator>0 && denominator<threshold));
        }
        var reasons=new ArrayList<String>();if(!excluded.isEmpty())reasons.add("IN_PROGRESS_POINTS_EXCLUDED");
        if(!records){points.clear();reasons.add("NO_BUSINESS_RECORDS");}
        else if(points.isEmpty())reasons.add("NO_VALID_SAMPLES");
        var facts=new ArrayList<Fact>();
        if(!points.isEmpty()) {
            for(String type:List.of("MAXIMUM","MINIMUM")) {
                var value=points.stream().map(Observation::value).min(type.equals("MAXIMUM")?Comparator.reverseOrder():Comparator.naturalOrder()).orElseThrow();
                var tied=points.stream().filter(p->p.value().compareTo(value)==0).toList();
                facts.add(fact(type,value,tied.stream().map(Observation::date).toList(),List.of(),tied,metric));
            }
            var pairs=new ArrayList<Span>();var up=new ArrayList<Span>();var down=new ArrayList<Span>();int runStart=0,sign=0;
            for(int i=1;i<points.size();i++) {
                var a=points.get(i-1);var b=points.get(i);boolean adjacent=a.date().plusDays(1).equals(b.date());
                int next=adjacent?b.value().compareTo(a.value()):0;
                if(adjacent)pairs.add(span(a,b,2,metric));
                if(!adjacent || next==0 || Integer.signum(next)!=sign) {
                    addRun(points,runStart,i-1,sign,up,down,metric);runStart=adjacent && next!=0?i-1:i;
                }
                sign=Integer.signum(next);
            }
            addRun(points,runStart,points.size()-1,sign,up,down,metric);
            for(String type:List.of("MAX_RISE","MAX_FALL")) {
                var candidates=pairs.stream().filter(p->type.equals("MAX_RISE")?p.delta().signum()>0:p.delta().signum()<0).toList();
                if(!candidates.isEmpty()) {
                    var value=candidates.stream().map(Span::delta).min(type.equals("MAX_RISE")?Comparator.reverseOrder():Comparator.naturalOrder()).orElseThrow();
                    var tied=candidates.stream().filter(p->p.delta().compareTo(value)==0).toList();
                    facts.add(fact(type,metric==Metric.CHECKIN_RATE || metric==Metric.NO_SHOW_RATE || metric==Metric.WAITLIST_CONVERSION_RATE || metric==Metric.ROOT_CANCELLATION_RATE?value.multiply(BigDecimal.valueOf(100)):value,List.of(),tied,samples(points,tied),metric));
                }
            }
            for(var entry:List.of(Map.entry("LONGEST_RISE",up),Map.entry("LONGEST_FALL",down)))if(!entry.getValue().isEmpty()) {
                int length=entry.getValue().stream().mapToInt(Span::pointCount).max().orElseThrow();
                var tied=entry.getValue().stream().filter(p->p.pointCount()==length).toList();
                facts.add(fact(entry.getKey(),BigDecimal.valueOf(length),List.of(),tied,samples(points,tied),metric));
            }
        }
        return new Result("TREND",VERSION,metadata,filter,metric,period,period.dateFrom(),period.dateTo(),period.periodStatus(),period.dataStatus(),period.quality(),threshold,points.size(),List.copyOf(excluded),List.copyOf(reasons),List.copyOf(facts));
    }
    private static List<Observation> samples(List<Observation> points,List<Span> spans) {
        return points.stream().filter(p->spans.stream().anyMatch(s->!p.date().isBefore(s.start().date()) && !p.date().isAfter(s.end().date()))).toList();
    }
    private static Span span(Observation a,Observation b,int count,Metric metric) {
        var delta=b.value().subtract(a.value());return new Span(a,b,count,delta,
            a.numerator()==null?null:delta.multiply(BigDecimal.valueOf(100)),a.value().signum()==0?null:delta.divide(a.value(),8,RoundingMode.HALF_UP),a.value().signum()==0?"ZERO_BASELINE":null);
    }
    private static void addRun(List<Observation> p,int start,int end,int sign,List<Span> up,List<Span> down,Metric metric) {
        if(sign!=0 && end-start>=2)(sign>0?up:down).add(span(p.get(start),p.get(end),end-start+1,metric));
    }
    private static Fact fact(String type,BigDecimal value,List<LocalDate> dates,List<Span> spans,List<Observation> samples,Metric metric) {
        var range=dates.isEmpty()?spans.stream().limit(10).map(s->s.start().date()+" — "+s.end().date()).toList():dates.stream().limit(10).map(LocalDate::toString).toList();
        int total=Math.max(dates.size(),spans.size());
        String unit=type.startsWith("LONGEST")?Messages.text("trend.days"):type.startsWith("MAX_") && spans.getFirst().percentagePoints()!=null?Messages.text("trend.points"):"";
        // Values for extrema retain their native fraction; rendering alone formats percent.
        boolean rate=!type.startsWith("LONGEST") && !type.startsWith("MAX_") && metric.name().endsWith("RATE");
        String text=Messages.text("trend."+type)+": "+number(rate?value.multiply(BigDecimal.valueOf(100)):value)+(rate?"%":unit)+" · "+String.join(", ",range)+" · "+Messages.text("trend.ties")+" "+total;
        if(samples.stream().anyMatch(Observation::smallSample))text+=" · "+Messages.text("trend.smallSample");
        return new Fact("T_"+metric+"_"+type,type,value,List.copyOf(dates),List.copyOf(spans),List.copyOf(samples),text);
    }
    private static String number(BigDecimal n){return n.setScale(8,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();}
    public static String render(JsonNode data) {
        var p=data.path("period");var out=new StringBuilder(Messages.text("trend.title")).append(" · ").append(data.path("metric").asString()).append(" · ").append(p.path("dateFrom").asString()).append(" — ").append(p.path("dateTo").asString()).append('\n');
        out.append(Messages.text("trend.samples")).append(": ").append(data.path("validSampleCount").asInt()).append(" · ").append(Messages.text("online.cutoff")).append(data.path("metadata").path("asOf").asString()).append('\n');
        for(var reason:data.path("reasonCodes"))out.append(Messages.text("trend."+reason.asString())).append('\n');
        for(var fact:data.path("facts"))out.append('[').append(fact.path("id").asString()).append("] ").append(fact.path("text").asString()).append('\n');
        if(p.path("quality").path("status").asString().equals("WARN"))out.append(Messages.text("online.qualityWarning"));
        return out.append(Messages.text("admin.trendNote")).toString();
    }
}
