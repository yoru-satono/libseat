package com.libseat.analytics.online;

import static com.libseat.analytics.online.OnlineAnalytics.*;
import static org.assertj.core.api.Assertions.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class TrendAnalysisTest {
    final LocalDate from=LocalDate.of(2026,11,1);
    final Metadata metadata=new Metadata("online-v1","2.0","BUSINESS_DB","Asia/Shanghai",Instant.parse("2026-11-20T00:00:00Z"),Instant.parse("2026-11-20T00:00:00Z"));
    final Filter filter=new Filter(null,null,null,null);
    OnlineAnalytics.Period period(long... values){
        var daily=new ArrayList<Day>();Counts total=Counts.zero();
        for(int i=0;i<values.length;i++){
            long v=Math.max(0,values[i]);var counts=new Counts(v,v,0,0,0,60*v,0,0,0);total=total.plus(counts);
            daily.add(new Day(from.plusDays(i),PeriodStatus.COMPLETE,values[i]<0?DataStatus.EMPTY:DataStatus.HAS_RECORDS,counts.metrics(v==0?0:1)));
        }
        return new OnlineAnalytics.Period(from,from.plusDays(values.length-1),PeriodStatus.COMPLETE,DataStatus.HAS_RECORDS,new Quality("PASS",List.of()),total.metrics(1),daily,Granularity.DAY,List.of());
    }
    TrendAnalysis.Fact fact(TrendAnalysis.Result r,String type){return r.facts().stream().filter(f->f.type().equals(type)).findFirst().orElseThrow();}
    @Test void tiesLargestChangesAndStrictRunsUseCalendarDays(){
        var result=TrendAnalysis.compute(metadata,filter,period(1,2,3,3,2,1,0,3),Metric.ROOT_RESERVATIONS,20);
        assertThat(fact(result,"MAXIMUM").dates()).containsExactly(from.plusDays(2),from.plusDays(3),from.plusDays(7));
        assertThat(fact(result,"LONGEST_RISE").spans().getFirst().pointCount()).isEqualTo(3);
        var falling=fact(result,"LONGEST_FALL").spans().getFirst();assertThat(falling.start().date()).isEqualTo(from.plusDays(3));assertThat(falling.end().date()).isEqualTo(from.plusDays(6));
        assertThat(fact(result,"MAX_RISE").value()).isEqualByComparingTo("3");assertThat(fact(result,"MAX_RISE").spans().getFirst().reasonCode()).isEqualTo("ZERO_BASELINE");
        assertThat(fact(result,"MAX_RISE").spans().getFirst().relativeChange()).isNull();
        assertThat(fact(result,"MAX_FALL").spans()).hasSize(3);
    }
    @Test void nullDenominatorsBreakRunsAndPercentagesUsePoints(){
        var p=period(1,2,0,3,4);var daily=new ArrayList<Day>();
        for(int i=0;i<5;i++){var c=new Counts(4,i==2?0:i, i==2?0:4-i,0,0,0,0,0,0);daily.add(new Day(from.plusDays(i),PeriodStatus.COMPLETE,DataStatus.HAS_RECORDS,c.metrics(1)));}
        p=new OnlineAnalytics.Period(p.dateFrom(),p.dateTo(),p.periodStatus(),p.dataStatus(),p.quality(),p.summary(),daily,Granularity.DAY,List.of());
        var result=TrendAnalysis.compute(metadata,filter,p,Metric.CHECKIN_RATE,20);
        assertThat(result.validSampleCount()).isEqualTo(4);assertThat(result.facts()).noneMatch(f->f.type().startsWith("LONGEST"));
        assertThat(fact(result,"MAX_RISE").value()).isEqualByComparingTo("25");assertThat(fact(result,"MAXIMUM").samples().getFirst().smallSample()).isTrue();
    }
    @Test void todayEmptyAndFlatPeriodsDoNotInventChanges(){
        var empty=period(-1,-1,-1);var e=TrendAnalysis.compute(metadata,filter,empty,Metric.ROOT_RESERVATIONS,20);assertThat(e.facts()).isEmpty();assertThat(e.reasonCodes()).contains("NO_BUSINESS_RECORDS");
        var flat=TrendAnalysis.compute(metadata,filter,period(2,2,2),Metric.ROOT_RESERVATIONS,20);assertThat(flat.facts()).hasSize(2);assertThat(fact(flat,"MAXIMUM").dates()).hasSize(3);
        var p=period(1,2,99);var days=new ArrayList<>(p.daily());days.set(2,new Day(from.plusDays(2),PeriodStatus.IN_PROGRESS,DataStatus.HAS_RECORDS,days.get(2).metrics()));
        var current=new OnlineAnalytics.Period(p.dateFrom(),p.dateTo(),PeriodStatus.IN_PROGRESS,p.dataStatus(),p.quality(),p.summary(),days,Granularity.DAY,List.of());
        var t=TrendAnalysis.compute(metadata,filter,current,Metric.ROOT_RESERVATIONS,20);assertThat(fact(t,"MAXIMUM").value()).isEqualByComparingTo("2");assertThat(t.excludedDates()).containsExactly(from.plusDays(2));
    }
    @Test void modelCompactionBoundsTiesWithoutChangingFullEvidence(){
        var p=period(java.util.stream.LongStream.range(0,40).map(x->1).toArray());var r=TrendAnalysis.compute(metadata,filter,p,Metric.ROOT_RESERVATIONS,20);
        var json=new ObjectMapper();var compact=json.valueToTree(com.libseat.ai.analytics.AiAnalyticsTools.forModel(r));
        assertThat(compact.has("period")).isFalse();assertThat(compact.path("facts").get(0).path("dates")).hasSize(10);assertThat(compact.path("facts").get(0).path("datesTotal").asInt()).isEqualTo(40);
        assertThat(r.facts().getFirst().dates()).hasSize(40);
    }
}
