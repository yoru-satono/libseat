package com.libseat.ai.report;

import com.libseat.ai.analytics.AiAnalyticsFixture;
import java.time.*;
import java.util.UUID;

public final class ReportFixture {
    public static final LocalDate WEEK=LocalDate.of(2026,11,16);
    public static final Clock CLOCK=Clock.fixed(Instant.parse("2026-11-23T02:00:00Z"),ZoneId.of("Asia/Shanghai"));
    public static void publish(AiAnalyticsFixture f){
        f.reset();f.writer.execute("truncate dws.library_day,meta.analytics_partitions");
        for(int i=-7;i<7;i++){
            LocalDate day=WEEK.plusDays(i);boolean old=i<0;
            f.writer.update("insert into meta.analytics_partitions values(?,?,?,'2026-11-23T00:00:00Z','PASS','2026-11-23T01:00:00Z')",day,UUID.randomUUID(),UUID.randomUUID());
            row(f,day,AiAnalyticsFixture.A,0,"QUIET",old?10:2,old?9:1,1,old?600:300,1,old?1:3);
            row(f,day,AiAnalyticsFixture.B,-1,"DISCUSSION",old?4:10,old?1:9,old?3:1,old?1200:1800,old?0:3,old?2:1);
        }
    }
    static void row(AiAnalyticsFixture f,LocalDate day,UUID library,int floor,String area,int roots,int checked,int noShow,int seconds,int converted,int expired){
        f.writer.update("insert into dws.library_day values(?,?,?,?,?,?,?,0,0,?,?,?,0)",day,library,floor,area,roots,checked,noShow,seconds,converted,expired);
    }
}
