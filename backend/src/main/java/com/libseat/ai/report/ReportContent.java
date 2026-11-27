package com.libseat.ai.report;

import com.libseat.ai.analytics.AiAnalyticsTools.Metric;
import java.math.*;
import java.util.*;
import tools.jackson.databind.JsonNode;

/** Versioned, deterministic presentation shared by the page and PDF. No model-written prose is published. */
public final class ReportContent {
    public static final String VERSION="weekly-v1";
    public record Fact(String id,String text) {}
    public record MetricRow(String metric,String label,String current,String previous,String numeratorDenominator,String previousNumeratorDenominator,String change) {}
    public record Point(String date,Double value) {}
    public record Trend(String title,String unit,List<Point> current,List<Point> previous) {}
    public record Document(JsonNode evidence,List<MetricRow> metrics,List<Fact> facts,List<Trend> trends,List<String> allowedSuggestions) {}
    public record Selection(List<String> summaryFactIds,List<String> changeFactIds,List<String> suggestions) {}
    private static final Map<String,String> SUGGESTIONS=Map.of(
            "CHECK_PUBLICATION","待验证：先核对缺失发布或质量告警，确认数据覆盖后再解释变化。",
            "CHECK_RESERVATIONS","待验证：结合开放安排与活动日历，核查预约量变化的可能因素。",
            "CHECK_NOSHOW","待验证：抽查提醒送达、取消窗口和预约规则，核查爽约现象的可能因素。",
            "CHECK_WAITLIST","待验证：核查候补通知与有效时间，确认候补流程是否存在阻碍。",
            "REVIEW_DATA_QUALITY","待验证：复核统计口径与输入批次；本报告不据相关性断言原因。");
    private ReportContent() {}
    public static Document build(JsonNode evidence) {
        var a=evidence.path("current");var b=evidence.path("previous");boolean comparable=evidence.path("comparable").asBoolean();
        var facts=new ArrayList<Fact>();var rows=new ArrayList<MetricRow>();
        facts.add(new Fact("F01",coverage("本期",a)));facts.add(new Fact("F02",coverage("前期",b)));
        int index=0;
        for(var metric:Metric.values()) {
            index++;String label=label(metric);var current=a.path("summary");var previous=b.path("summary");
            String av=value(current.get(metric.key),metric),bv=value(previous.get(metric.key),metric);
            if(current.isMissingNode() || current.isNull())av="未发布";
            if(previous.isMissingNode() || previous.isNull())bv="未发布";
            var delta=evidence.path("changes").path(metric.name());String change;
            if(!comparable)change="数据不完整，暂不比较";
            else if(delta.path("delta").isNull() || delta.path("delta").isMissingNode())change="暂无可判定数据";
            else {
                change=metric.numerator==null?signed(delta.path("delta").decimalValue())+(metric==Metric.USAGE_MINUTES?" 分钟":"")
                        :signed(delta.path("percentagePoints").decimalValue())+" 个百分点";
                change+="；相对变化"+(delta.path("relativeChange").isNull()?"不可计算（前期为零）":signed(delta.path("relativeChange").decimalValue().multiply(BigDecimal.valueOf(100)))+"%");
                facts.add(new Fact("D0"+index,label+"："+change+"。"));
            }
            String fraction=fraction(current,metric),previousFraction=fraction(previous,metric);
            rows.add(new MetricRow(metric.name(),label,av,bv,fraction,previousFraction,change));
            facts.add(new Fact("M0"+index,label+"：本期"+av+(fraction.isEmpty()?"":"（分子/分母 "+fraction+"）")+"，前期"+bv+(previousFraction.isEmpty()?"":"（分子/分母 "+previousFraction+"）")+"。"));
        }
        var suggestions=new ArrayList<String>();
        if(!comparable || "WARN".equals(a.path("quality").asString()) || "WARN".equals(b.path("quality").asString()))suggestions.add("CHECK_PUBLICATION");
        if(a.path("summary").path("rootReservationCount").asLong()>0)suggestions.add("CHECK_RESERVATIONS");
        if(a.path("summary").path("noShowDenominator").asLong()>0)suggestions.add("CHECK_NOSHOW");
        if(a.path("summary").path("waitlistDenominator").asLong()>0)suggestions.add("CHECK_WAITLIST");
        suggestions.add("REVIEW_DATA_QUALITY");
        var trends=List.of(new Trend("根预约数每日趋势","条",points(a,"rootReservationCount"),points(b,"rootReservationCount")),
                new Trend("爽约率每日趋势","%",points(a,"noShowRate"),points(b,"noShowRate")));
        return new Document(evidence,List.copyOf(rows),List.copyOf(facts),trends,List.copyOf(suggestions));
    }
    public static Selection validate(JsonNode json,Document document) {
        if(!json.isObject() || json.size()!=3)throw invalid();
        var summary=ids(json.get("summaryFactIds"),1,3);var changes=ids(json.get("changeFactIds"),0,3);var suggestions=ids(json.get("suggestions"),1,3);
        var factIds=document.facts().stream().map(Fact::id).toList();
        if(summary.stream().anyMatch(id -> !factIds.contains(id) || id.startsWith("D"))
                || changes.stream().anyMatch(id -> !id.startsWith("D") || !factIds.contains(id))
                || suggestions.stream().anyMatch(id -> !document.allowedSuggestions().contains(id)))throw invalid();
        return new Selection(summary,changes,suggestions);
    }
    private static List<String> ids(JsonNode node,int min,int max) {
        if(node==null || !node.isArray() || node.size()<min || node.size()>max)throw invalid();
        var values=new ArrayList<String>();for(var item:node){if(!item.isString())throw invalid();values.add(item.asString());}
        if(new HashSet<>(values).size()!=values.size())throw invalid();return List.copyOf(values);
    }
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("Invalid report selection");}
    public static List<String> statements(Document d,List<String> ids){return ids.stream().map(id -> d.facts().stream().filter(f -> f.id().equals(id)).findFirst().orElseThrow()).map(f -> "["+f.id()+"] "+f.text()).toList();}
    public static List<String> suggestions(Selection s){return s.suggestions().stream().map(SUGGESTIONS::get).toList();}
    public static String label(Metric m){return switch(m){case ROOT_RESERVATIONS->"根预约数";case CHECKIN_RATE->"签到率";case NO_SHOW_RATE->"爽约率";case USAGE_MINUTES->"系统记录使用分钟数";case WAITLIST_CONVERSION_RATE->"候补记录转化率";};}
    private static String value(JsonNode value,Metric metric){if(value==null || value.isNull())return "暂无可判定数据";return number(value.decimalValue().multiply(metric.numerator==null?BigDecimal.ONE:BigDecimal.valueOf(100)))+(metric.numerator==null?(metric==Metric.USAGE_MINUTES?" 分钟":""):"%");}
    private static String fraction(JsonNode value,Metric metric){return metric.numerator==null || value.isNull() || value.isMissingNode()?"":value.path(metric.numerator).asString()+" / "+value.path(metric.denominator).asString();}
    private static String signed(BigDecimal v){return (v.signum()>0?"+":"")+number(v);}
    private static String number(BigDecimal v){return v.setScale(2,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();}
    public static String coverage(String label,JsonNode p){return label+" "+p.path("dateFrom").asString()+" 至 "+p.path("dateTo").asString()+"，已发布 "+p.path("publishedDays").asInt()+" / 7 天"+(p.path("missingDates").isEmpty()?"。":"；缺失日期："+String.join("、",p.path("missingDates").valueStream().map(JsonNode::asString).toList())+"。");}
    private static List<Point> points(JsonNode period,String key){return period.path("daily").valueStream().map(p -> {var value=p.path("metrics").get(key);return new Point(p.path("businessDate").asString(),value==null || value.isNull()?null:value.asDouble()*(key.endsWith("Rate")?100:1));}).toList();}
}
