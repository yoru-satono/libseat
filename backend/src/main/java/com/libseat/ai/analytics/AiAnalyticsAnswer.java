package com.libseat.ai.analytics;

import com.libseat.ai.AiQueryResult;
import java.math.*;
import java.util.*;
import tools.jackson.databind.*;

/** Numeric conclusions are rendered from verified facts, never from generated arithmetic or inferred causes. */
public final class AiAnalyticsAnswer {
    private AiAnalyticsAnswer() {}
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final Map<String,String> LABELS=Map.of("rootReservationCount","根预约数","checkinRate","签到率","noShowRate","爽约率","usageMinutes","系统记录使用分钟数","waitlistConversionRate","候补记录转化率");
    public static String render(List<AiQueryResult> results) {
        AiQueryResult chosen=null;
        for(var result:results)if(Set.of("queryMetrics","comparePeriods").contains(result.type()))chosen=result;
        if(chosen==null)for(var result:results)if(result.type().equals("getPublicationStatus"))chosen=result;
        if(chosen==null)return results.isEmpty()?null:"已找到分析范围，请根据图书馆结果卡明确选择后继续查询。";
        var data=JSON.valueToTree(chosen.data());var current=data.path("current");var previous=data.path("previous");
        var out=new StringBuilder("本期 ").append(range(current)).append("；已发布 ").append(current.path("publishedDays").asInt()).append(" 天。");
        if(!previous.isMissingNode() && !previous.isNull())out.append("前期 ").append(range(previous)).append("；已发布 ").append(previous.path("publishedDays").asInt()).append(" 天。");
        out.append('\n');
        if(!current.path("coverage").asString().equals("COMPLETE") || !previous.isMissingNode() && !previous.isNull() && !previous.path("coverage").asString().equals("COMPLETE")){
            out.append("日期未完整发布，仅展示已发布部分，不计算差值或排名。缺失日期见结果卡片；未发布不是零。\n");
        }
        if(current.hasNonNull("summary")){
            var summary=current.path("summary");
            for(String key:List.of("rootReservationCount","checkinRate","noShowRate","usageMinutes","waitlistConversionRate"))
                out.append(LABELS.get(key)).append("：").append(value(summary.path(key),key.endsWith("Rate"))).append(key.equals("usageMinutes")?" 分钟":"").append("；");
            out.append('\n');
        }
        var metric=AiAnalyticsTools.Metric.valueOf(data.path("metric").asString("ROOT_RESERVATIONS"));boolean rate=metric.numerator!=null;
        if(data.path("ranking").isArray() && !data.path("ranking").isEmpty()){
            var first=data.path("ranking").get(0);
            out.append("按").append(LABELS.get(metric.key)).append(data.path("direction").asString().equals("ASC")?"升序":"降序").append("，首位为")
                    .append(first.path("libraryName").asString()).append("，数值 ").append(value(first.path("value"),rate)).append("。");
            if(first.hasNonNull("change"))out.append(change(first.path("change"),rate));
            out.append("比例分母为零、无可判定比率的图书馆排除 ").append(data.path("excludedLibraries").asInt()).append(" 家。各馆结果见排名卡片。\n");
        }else if(data.hasNonNull("change"))out.append(LABELS.get(metric.key)).append(change(data.path("change"),rate)).append('\n');
        if(current.hasNonNull("asOfFrom"))out.append("本期统计截点 ").append(current.path("asOfFrom").asString())
                .append(current.path("asOfFrom").equals(current.path("asOfTo"))?"":" 至 "+current.path("asOfTo").asString()).append("（按原始偏移显示）。\n");
        if(current.path("quality").asString().equals("WARN") || previous.path("quality").asString().equals("WARN"))out.append("存在发布质量告警，请核对证据。\n");
        return out.append("以上为离线发布结果，变化原因仍需进一步验证；分子分母及批次详见卡片。").toString();
    }
    private static String range(JsonNode period){return period.path("dateFrom").asString()+" 至 "+period.path("dateTo").asString();}
    private static String change(JsonNode change,boolean rate){
        String delta=value(change.path(rate?"percentagePoints":"delta"),false);
        return "变化 "+delta+(rate?" 个百分点":"")+"，相对变化 "+value(change.path("relativeChange"),true)+"。"+(change.hasNonNull("reason")?change.path("reason").asString()+"。":"");
    }
    private static String value(JsonNode value,boolean rate){
        if(value.isMissingNode() || value.isNull())return "暂无可判定数值";
        var n=new BigDecimal(value.asText());if(rate)n=n.multiply(BigDecimal.valueOf(100));
        return n.setScale(2,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()+(rate?"%":"");
    }
}
