package com.libseat.ai.analytics;

import java.time.LocalDate;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** Synthetic published warehouse. Owner is used only by fixtures; application reads use a SELECT-only role. */
public final class AiAnalyticsFixture implements AutoCloseable {
    public static final UUID A=UUID.fromString("10000000-0000-0000-0000-000000000001"),B=UUID.fromString("10000000-0000-0000-0000-000000000002"),ZERO=UUID.fromString("10000000-0000-0000-0000-000000000003");
    public final PostgreSQLContainer<?> db=new PostgreSQLContainer<>("postgres:17-alpine")
            .withCreateContainerCmdModifier(cmd -> cmd.withName("libseat-test-ai4-warehouse-"+UUID.randomUUID().toString().substring(0,8)));
    public final JdbcTemplate writer;
    public final DataSource reader;
    public AiAnalyticsFixture(){
        db.start();writer=new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(),db.getUsername(),db.getPassword()));
        writer.execute("create schema dim");writer.execute("create schema dws");writer.execute("create schema meta");
        writer.execute("create table dim.library(library_id uuid primary key,name text not null)");
        writer.execute("""
                create table dws.library_day(business_date date,library_id uuid,floor smallint,area text,
                root_reservation_count bigint,checked_root_count bigint,no_show_root_count bigint,active_root_count bigint,cancelled_root_count bigint,
                usage_seconds bigint,converted_waitlist_count bigint,expired_waitlist_count bigint,pending_waitlist_count bigint)
                """);
        writer.execute("create table meta.analytics_partitions(business_date date primary key,run_id uuid,input_run_id uuid,as_of timestamptz,quality_status text,generated_at timestamptz)");
        writer.execute("create role ai4_reader login password 'fixture-only'");writer.execute("grant usage on schema dim,dws,meta to ai4_reader");
        writer.execute("grant select on all tables in schema dim,dws,meta to ai4_reader");
        reader=new DriverManagerDataSource(db.getJdbcUrl(),"ai4_reader","fixture-only");reset();
    }
    public void reset(){
        writer.execute("truncate dws.library_day,dim.library,meta.analytics_partitions");
        writer.update("insert into dim.library values(?,?),(?,?),(?,?)",A,"甲馆",B,"乙馆",ZERO,"空馆");
        for(int d=1;d<=4;d++){
            var day=LocalDate.of(2026,11,d);boolean previous=d<3;
            writer.update("insert into meta.analytics_partitions values(?,?,?,'2026-11-05T00:00:00Z','PASS','2026-11-05T01:00:00Z')",day,UUID.randomUUID(),UUID.randomUUID());
            row(day,A,0,"QUIET",previous?10:2,previous?9:1,1,previous?600:300,1,previous?1:3);
            row(day,B,-1,"DISCUSSION",previous?4:10,previous?1:9,previous?3:1,previous?1200:1800,previous?0:3,previous?2:1);
        }
    }
    void row(LocalDate day,UUID library,int floor,String area,long roots,long checked,long noShow,long seconds,long converted,long expired){
        writer.update("insert into dws.library_day values(?,?,?,?,?,?,?,0,0,?,?,?,0)",day,library,floor,area,roots,checked,noShow,seconds,converted,expired);
    }
    @Override public void close(){db.close();}
}
