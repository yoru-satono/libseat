package com.libseat.ai.report;

import com.libseat.common.Messages;

import com.libseat.ai.analytics.AiAnalyticsTools.Metric;
import java.math.*;
import java.util.*;
import tools.jackson.databind.JsonNode;

/** Versioned, deterministic presentation shared by the page and PDF. No model-written prose is published. */
public final class ReportContent {
    public static final String VERSION="weekly-v1";
    public static final String ONLINE_VERSION="weekly-online-v1";
    public static final String ONLINE_V2="weekly-online-v2";
    public record Fact(String id,String text) {}
    public record MetricRow(String metric,String label,String current,String previous,String numeratorDenominator,String previousNumeratorDenominator,String change) {}
    public record Point(String date,Double value) {}
    public record Trend(String title,String unit,List<Point> current,List<Point> previous) {}
    public record Document(JsonNode evidence,List<MetricRow> metrics,List<Fact> facts,List<Trend> trends,List<String> allowedSuggestions) {}
    public record Selection(List<String> summaryFactIds,List<String> changeFactIds,List<String> suggestions) {}
    private static final Map<String,String> SUGGESTIONS=Map.of(
            "CHECK_PUBLICATION","reportContent.message",
            "CHECK_RESERVATIONS","reportContent.message2",
            "CHECK_NOSHOW","reportContent.message3",
            "CHECK_WAITLIST","reportContent.message4",
            "REVIEW_DATA_QUALITY","reportContent.message5");
    private ReportContent() {}
    public static Document build(JsonNode evidence) { return build(evidence,false); }
    public static Document buildV2(JsonNode evidence) { return build(evidence,true); }
    private static Document build(JsonNode evidence,boolean modern) {
        var a=evidence.path("current");var b=evidence.path("previous");boolean comparable=evidence.path("comparable").asBoolean();
        var facts=new ArrayList<Fact>();var rows=new ArrayList<MetricRow>();
        facts.add(new Fact("F01",coverage(Messages.text("reportContent.message6"),a)));facts.add(new Fact("F02",coverage(Messages.text("reportContent.message7"),b)));
        int index=0;
        for(var metric:modern?List.of(Metric.values()):com.libseat.ai.analytics.AiAnalyticsTools.WEEKLY_METRICS) {
            index++;String label=label(metric);var current=a.path("summary");var previous=b.path("summary");
            String av=value(current.get(metric.key),metric),bv=value(previous.get(metric.key),metric);
            if(current.isMissingNode() || current.isNull())av=Messages.text("reportContent.message8");
            if(previous.isMissingNode() || previous.isNull())bv=Messages.text("reportContent.message8");
            var delta=evidence.path("changes").path(metric.name());String change;
            if(!comparable)change=Messages.text("reportContent.message9");
            else if(delta.path("delta").isNull() || delta.path("delta").isMissingNode())change=Messages.text("reportContent.message10");
            else {
                change=metric.numerator==null?signed(delta.path("delta").decimalValue())+(metric==Metric.USAGE_MINUTES?Messages.text("reportContent.message11"):"")
                        :signed(delta.path("percentagePoints").decimalValue())+Messages.text("reportContent.message12");
                change+=Messages.text("reportContent.message13")+(delta.path("relativeChange").isNull()?Messages.text("reportContent.message14"):signed(delta.path("relativeChange").decimalValue().multiply(BigDecimal.valueOf(100)))+"%");
                facts.add(new Fact("D0"+index,label+Messages.text("punctuation.colon")+change+Messages.text("punctuation.period")));
            }
            String fraction=fraction(current,metric),previousFraction=fraction(previous,metric);
            rows.add(new MetricRow(metric.name(),label,av,bv,fraction,previousFraction,change));
            facts.add(new Fact("M0"+index,label+Messages.text("reportContent.message15")+av+(fraction.isEmpty()?"":Messages.text("reportContent.message16")+fraction+Messages.text("punctuation.closeParenthesis"))+Messages.text("reportContent.message17")+bv+(previousFraction.isEmpty()?"":Messages.text("reportContent.message16")+previousFraction+Messages.text("punctuation.closeParenthesis"))+Messages.text("punctuation.period")));
        }
        var suggestions=new ArrayList<String>();
        if(!comparable || "WARN".equals(quality(a)) || "WARN".equals(quality(b)))suggestions.add(evidence.has("metadata")?"REVIEW_DATA_QUALITY":"CHECK_PUBLICATION");
        if(a.path("summary").path("rootReservationCount").asLong()>0)suggestions.add("CHECK_RESERVATIONS");
        if(a.path("summary").path("noShowDenominator").asLong()>0)suggestions.add("CHECK_NOSHOW");
        if(a.path("summary").path("waitlistDenominator").asLong()>0)suggestions.add("CHECK_WAITLIST");
        suggestions.add("REVIEW_DATA_QUALITY");
        var trends=new ArrayList<>(List.of(new Trend(Messages.text("reportContent.message18"),Messages.text("reportContent.message19"),points(a,"rootReservationCount"),points(b,"rootReservationCount")),
                new Trend(Messages.text("reportContent.message20"),"%",points(a,"noShowRate"),points(b,"noShowRate"))));
        if(modern) {
            trends.add(new Trend(label(Metric.CHECKED_IN_USERS),Messages.text("trend.users"),points(a,"checkedInUserCount"),points(b,"checkedInUserCount")));
            trends.add(new Trend(label(Metric.ROOT_CANCELLATION_RATE),"%",points(a,"rootCancellationRate"),points(b,"rootCancellationRate")));
            for(String period:List.of("current","previous")){
                for(var result:evidence.path(period+"Trends")) {
                    String context=Messages.text(period.equals("current")?"reportContent.message6":"reportContent.message7")+" · "+label(Metric.valueOf(result.path("metric").asString()))+" · ";
                    for(var reason:result.path("reasonCodes"))facts.add(new Fact("T_"+period+"_"+result.path("metric").asString()+"_"+reason.asString(),context+Messages.text("trend."+reason.asString())));
                    for(var fact:result.path("facts")){
                        String type=fact.path("type").asString();
                        facts.add(new Fact((type.equals("MAXIMUM") || type.equals("MINIMUM")?"T_":"D_T_")+period+"_"+fact.path("id").asString(),
                            context+fact.path("text").asString()));
                    }
                }
                facts.add(new Fact("P_"+period,Messages.text(period.equals("current")?"reportContent.message6":"reportContent.message7")+" · "+com.libseat.ai.analytics.AiAnalyticsAnswer.process(evidence.path(period+"Waitlist"))));
            }
            int threshold=evidence.path("smallSampleThreshold").asInt(20);
            if(a.path("summary").path("noShowDenominator").asLong()<threshold)suggestions.remove("CHECK_NOSHOW");
            var process=evidence.path("currentWaitlist");
            if(!process.path("coverage").path("status").asString().equals("SUFFICIENT") || process.path("notifiedConversion").path("denominator").asLong()<threshold){suggestions.remove("CHECK_WAITLIST");suggestions.add("REVIEW_DATA_QUALITY");}
            String namespace=com.libseat.ai.knowledge.KnowledgeCatalog.hash(evidence.has("reportId")?evidence.path("reportId").asString():evidence.toString()).substring(0,16);
            facts.replaceAll(f->new Fact(f.id()+"_"+namespace,f.text()));
        }
        return new Document(evidence,List.copyOf(rows),List.copyOf(facts),trends,List.copyOf(new LinkedHashSet<>(suggestions)));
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
    public static List<String> suggestions(Selection s){return s.suggestions().stream().map(SUGGESTIONS::get).map(Messages::text).toList();}
    public static String label(Metric m){return switch(m){case ROOT_RESERVATIONS->Messages.text("reportContent.message21");case CHECKIN_RATE->Messages.text("reportContent.message22");case NO_SHOW_RATE->Messages.text("reportContent.message23");case USAGE_MINUTES->Messages.text("reportContent.message24");case WAITLIST_CONVERSION_RATE->Messages.text("reportContent.message25");case CHECKED_IN_USERS->Messages.text("online.checkedInUsers");case USAGE_MINUTES_PER_CHECKED_IN_USER->Messages.text("online.usagePerUser");case ROOT_CANCELLATION_RATE->Messages.text("online.cancellationRate");};}
    private static String value(JsonNode value,Metric metric){if(value==null || value.isNull())return Messages.text("reportContent.message10");return number(value.decimalValue().multiply(metric.numerator==null?BigDecimal.ONE:BigDecimal.valueOf(100)))+(metric.numerator==null?(metric==Metric.USAGE_MINUTES?Messages.text("reportContent.message11"):""):"%");}
    private static String fraction(JsonNode value,Metric metric){return metric.numerator==null || value.isNull() || value.isMissingNode()?"":value.path(metric.numerator).asString()+" / "+value.path(metric.denominator).asString();}
    private static String signed(BigDecimal v){return (v.signum()>0?"+":"")+number(v);}
    private static String number(BigDecimal v){return v.setScale(2,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();}
    public static String quality(JsonNode period){var q=period.path("quality");return q.isObject()?q.path("status").asString():q.asString();}
    public static String coverage(String label,JsonNode p){if(p.has("periodStatus"))return label+" "+p.path("dateFrom").asString()+" — "+p.path("dateTo").asString()+" · "+Messages.text("online."+(p.path("periodStatus").asString().equals("IN_PROGRESS")?"inProgress":"complete"));return label+" "+p.path("dateFrom").asString()+Messages.text("reportContent.message26")+p.path("dateTo").asString()+Messages.text("reportContent.message27")+p.path("publishedDays").asInt()+Messages.text("reportContent.message28")+(p.path("missingDates").isEmpty()?Messages.text("punctuation.period"):Messages.text("reportContent.message29")+String.join(Messages.text("punctuation.listSeparator"),p.path("missingDates").valueStream().map(JsonNode::asString).toList())+Messages.text("punctuation.period"));}
    private static List<Point> points(JsonNode period,String key){return period.path("daily").valueStream().map(p -> {var value=p.path("metrics").get(key);return new Point(p.path("businessDate").asString(),value==null || value.isNull()?null:value.asDouble()*(key.endsWith("Rate")?100:1));}).toList();}
}
