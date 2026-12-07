package com.libseat.ai.analytics;

import com.libseat.common.Messages;

import com.libseat.ai.AiQueryResult;
import java.math.*;
import java.util.*;
import tools.jackson.databind.*;

/** Numeric conclusions are rendered from verified facts, never from generated arithmetic or inferred causes. */
public final class AiAnalyticsAnswer {
    private AiAnalyticsAnswer() {}
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final Map<String,String> LABELS=Map.of("rootReservationCount","aiAnalyticsAnswer.message","checkinRate","aiAnalyticsAnswer.message2","noShowRate","aiAnalyticsAnswer.message3","usageMinutes","aiAnalyticsAnswer.message4","waitlistConversionRate","aiAnalyticsAnswer.message5","checkedInUserCount","online.checkedInUsers","usageMinutesPerCheckedInUser","online.usagePerUser","rootCancellationRate","online.cancellationRate");
    public static String render(List<AiQueryResult> results) {
        var groups=new ArrayList<String>();var seen=new HashSet<String>();
        for(var result:results)if(Set.of("queryMetrics","comparePeriods","getWaitlistProcess","queryTrends").contains(result.type())) {
            var tree=JSON.valueToTree(result.data());var canonical=tree.deepCopy();
            // queriedAt is delivery metadata, while differing calculation cutoffs remain distinct.
            if(canonical instanceof tools.jackson.databind.node.ObjectNode obj){obj.remove("queriedAt");if(obj.path("metadata") instanceof tools.jackson.databind.node.ObjectNode meta)meta.remove("queriedAt");}
            if(!seen.add(JSON.writeValueAsString(canonical)))continue;
            String body=result.type().equals("queryTrends")?com.libseat.analytics.online.TrendAnalysis.render(tree):renderOne(List.of(result));
            var filter=tree.path("filter");
            groups.add("["+result.id()+"] "+filter.path("libraryName").asString(Messages.text("aiAnalyticsTools.message5"))+" · "+filter.path("floor").asString("—")+" · "+filter.path("area").asString("—")+" · "+tree.path("metric").asString(tree.path("kind").asString())+"\n"+body);
        }
        if(!groups.isEmpty())for(var result:results)if(Set.of("getAnalyticsStatus","getPublicationStatus").contains(result.type()))groups.add("["+result.id()+"] "+renderOne(List.of(result)));
        return groups.isEmpty()?renderOne(results):String.join("\n\n",groups);
    }
    private static String renderOne(List<AiQueryResult> results) {
        AiQueryResult chosen=null;
        for(var result:results)if(Set.of("queryMetrics","comparePeriods","getWaitlistProcess").contains(result.type()))chosen=result;
        if(chosen==null)for(var result:results)if(result.type().equals("getPublicationStatus"))chosen=result;
        if(chosen==null)for(var result:results)if(result.type().equals("getAnalyticsStatus")){
            var state=JSON.valueToTree(result.data());return Messages.text(state.path("available").asBoolean()?"online.available":"online.unavailable");
        }
        if(chosen==null)return results.isEmpty()?null:Messages.text("aiAnalyticsAnswer.message6");
        var data=JSON.valueToTree(chosen.data());
        if(data.path("kind").asString().equals("WAITLIST_PROCESS"))return process(data);
        if(data.has("metadata"))return online(data);var current=data.path("current");var previous=data.path("previous");
        var out=new StringBuilder(Messages.text("aiAnalyticsAnswer.message7")).append(range(current)).append(Messages.text("aiAnalyticsAnswer.message8")).append(current.path("publishedDays").asInt()).append(Messages.text("aiAnalyticsAnswer.message9"));
        if(!previous.isMissingNode() && !previous.isNull())out.append(Messages.text("aiAnalyticsAnswer.message10")).append(range(previous)).append(Messages.text("aiAnalyticsAnswer.message8")).append(previous.path("publishedDays").asInt()).append(Messages.text("aiAnalyticsAnswer.message9"));
        out.append('\n');
        if(!current.path("coverage").asString().equals("COMPLETE") || !previous.isMissingNode() && !previous.isNull() && !previous.path("coverage").asString().equals("COMPLETE")){
            out.append(Messages.text("aiAnalyticsAnswer.message11"));
        }
        if(current.hasNonNull("summary")){
            var summary=current.path("summary");
            for(String key:List.of("rootReservationCount","checkinRate","noShowRate","usageMinutes","waitlistConversionRate"))
                out.append(Messages.text(LABELS.get(key))).append(Messages.text("punctuation.colon")).append(value(summary.path(key),key.endsWith("Rate"))).append(key.equals("usageMinutes")?Messages.text("aiAnalyticsAnswer.message12"):"").append(Messages.text("punctuation.semicolon"));
            out.append('\n');
        }
        var metric=AiAnalyticsTools.Metric.valueOf(data.path("metric").asString("ROOT_RESERVATIONS"));boolean rate=metric.numerator!=null;
        if(data.path("ranking").isArray() && !data.path("ranking").isEmpty()){
            var first=data.path("ranking").get(0);
            out.append(Messages.text("aiAnalyticsAnswer.message13")).append(Messages.text(LABELS.get(metric.key))).append(data.path("direction").asString().equals("ASC")?Messages.text("aiAnalyticsAnswer.message14"):Messages.text("aiAnalyticsAnswer.message15")).append(Messages.text("aiAnalyticsAnswer.message16"))
                    .append(first.path("libraryName").asString()).append(Messages.text("aiAnalyticsAnswer.message17")).append(value(first.path("value"),rate)).append(Messages.text("punctuation.period"));
            if(first.hasNonNull("change"))out.append(change(first.path("change"),rate));
            out.append(Messages.text("aiAnalyticsAnswer.message18")).append(data.path("excludedLibraries").asInt()).append(Messages.text("aiAnalyticsAnswer.message19"));
        }else if(data.hasNonNull("change"))out.append(Messages.text(LABELS.get(metric.key))).append(change(data.path("change"),rate)).append('\n');
        if(current.hasNonNull("asOfFrom"))out.append(Messages.text("aiAnalyticsAnswer.message20")).append(current.path("asOfFrom").asString())
                .append(current.path("asOfFrom").equals(current.path("asOfTo"))?"":Messages.text("aiAnalyticsAnswer.message21")+current.path("asOfTo").asString()).append(Messages.text("aiAnalyticsAnswer.message22"));
        if(current.path("quality").asString().equals("WARN") || previous.path("quality").asString().equals("WARN"))out.append(Messages.text("aiAnalyticsAnswer.message23"));
        return out.append(Messages.text("aiAnalyticsAnswer.message24")).toString();
    }
    private static String online(JsonNode data) {
        var out=new StringBuilder(Messages.text("online.source"));
        out.append(" · ").append(data.path("metadata").path("asOf").asString()).append('\n');
        var a=data.path("current");var b=data.path("previous");
        out.append(range(a)).append(" · ").append(Messages.text(a.path("periodStatus").asString().equals("IN_PROGRESS")?"online.inProgress":"online.complete")).append('\n');
        for(var metric:com.libseat.ai.analytics.AiAnalyticsTools.Metric.values()) {
            if(!a.path("summary").has(metric.key))continue;
            out.append(Messages.text(LABELS.get(metric.key))).append(Messages.text("punctuation.colon"))
                .append(value(a.path("summary").path(metric.key),metric.numerator!=null)).append(metric==com.libseat.ai.analytics.AiAnalyticsTools.Metric.USAGE_MINUTES?Messages.text("aiAnalyticsAnswer.message12"):"");
            if(metric==AiAnalyticsTools.Metric.ROOT_CANCELLATION_RATE)out.append(" (").append(value(a.path("summary").path(metric.numerator),false)).append(" / ").append(value(a.path("summary").path(metric.denominator),false)).append(')');
            out.append('\n');
        }
        if(!b.isNull() && !b.isMissingNode()) {
            out.append(range(b)).append('\n');
            if(!data.path("comparable").asBoolean())out.append(Messages.text("online.notComparable"));
            else if(data.hasNonNull("change"))out.append(change(data.path("change"),data.path("metric").asString().endsWith("RATE"))).append('\n');
        }
        if(data.path("ranking").isArray() && !data.path("ranking").isEmpty())out.append(Messages.text("online.rankingFirst")).append(data.path("ranking").get(0).path("libraryName").asString()).append('\n');
        if(a.path("quality").path("status").asString().equals("WARN"))out.append(Messages.text("online.qualityWarning"));
        return out.append(Messages.text("online.factNote")).toString();
    }
    public static String process(JsonNode data) {
        var out=new StringBuilder(Messages.text("online.processTitle")).append(" · ").append(range(data)).append(" · ").append(data.path("metadata").path("asOf").asString()).append('\n');
        var coverage=data.path("coverage");
        out.append(Messages.text("online.coverage")).append(": ").append(value(coverage.path("completeCount"),false)).append(" / ").append(value(coverage.path("incompleteCount"),false)).append('\n');
        out.append(Messages.text("online.collectionStart")).append(": ").append(coverage.path("collectionStartedAt").asString("—")).append('\n');
        if(data.path("periodStatus").asString().equals("IN_PROGRESS"))out.append(Messages.text("online.inProgress")).append('\n');
        if(coverage.path("status").asString().equals("INSUFFICIENT"))out.append(Messages.text("online.insufficient")).append('\n');
        var c=data.path("notifiedConversion");
        out.append(Messages.text("online.notifiedConversion")).append(": ").append(value(c.path("rate"),true)).append(" (").append(value(c.path("numerator"),false)).append(" / ").append(value(c.path("denominator"),false)).append(")\n");
        out.append(Messages.text("online.confirmSource")).append(": ").append(value(c.path("sources").path("waitlistConfirm"),false)).append("; ")
            .append(Messages.text("online.matchSource")).append(": ").append(value(c.path("sources").path("reservationMatch"),false)).append('\n');
        out.append(Messages.text("online.pendingNotified")).append(": ").append(value(data.path("pendingNotifiedCount"),false)).append('\n');
        for(String key:List.of("creationToTermination","creationToConversion"))out.append(Messages.text("online."+key)).append(": ")
            .append(value(data.path(key).path("averageMinutes"),false)).append(" (").append(Messages.text("online.samples")).append(": ").append(value(data.path(key).path("sampleCount"),false)).append(")\n");
        for(var reason:data.path("terminalReasons"))out.append(Messages.text("online."+reason.path("reason").asString())).append(": ").append(value(reason.path("count"),false)).append('\n');
        return out.append(Messages.text("online.notifiedDefinition")).toString();
    }
    private static String range(JsonNode period){return period.path("dateFrom").asString()+Messages.text("aiAnalyticsAnswer.message21")+period.path("dateTo").asString();}
    private static String change(JsonNode change,boolean rate){
        String delta=value(change.path(rate?"percentagePoints":"delta"),false);
        return Messages.text("aiAnalyticsAnswer.message25")+delta+(rate?Messages.text("aiAnalyticsAnswer.message26"):"")+Messages.text("aiAnalyticsAnswer.message27")+value(change.path("relativeChange"),true)+Messages.text("punctuation.period")+(change.hasNonNull("reason")?change.path("reason").asString()+Messages.text("punctuation.period"):"");
    }
    private static String value(JsonNode value,boolean rate){
        if(value.isMissingNode() || value.isNull())return Messages.text("aiAnalyticsAnswer.message28");
        var n=new BigDecimal(value.asText());if(rate)n=n.multiply(BigDecimal.valueOf(100));
        return n.setScale(2,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()+(rate?"%":"");
    }
}
