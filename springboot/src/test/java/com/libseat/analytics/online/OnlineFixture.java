package com.libseat.analytics.online;

import java.time.*;
import java.util.*;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.containers.PostgreSQLContainer;
import tools.jackson.databind.*;
import static com.libseat.analytics.online.OnlineAnalytics.*;

final class OnlineFixture implements AutoCloseable {
    final PostgreSQLContainer<?> db=new PostgreSQLContainer<>("postgres:17-alpine")
        .withCreateContainerCmdModifier(c->c.withName("libseat-test-online-analytics-"+UUID.randomUUID().toString().substring(0,8)))
        .withInitScript("db/init/01_schema.sql");
    final JdbcTemplate writer;
    final HikariDataSource reader;
    final ObjectMapper json=new ObjectMapper();
    final UUID owner=UUID.randomUUID();
    OnlineFixture() {
        db.start();
        var source=new org.springframework.jdbc.datasource.DriverManagerDataSource(db.getJdbcUrl(),db.getUsername(),db.getPassword());
        writer=new JdbcTemplate(source);
        var grants=new ResourceDatabasePopulator(new ClassPathResource("db/analytics/01_reader.sql"));
        grants.setSeparator(org.springframework.jdbc.datasource.init.ScriptUtils.EOF_STATEMENT_SEPARATOR); grants.execute(source);
        writer.execute("create role online_test_reader login password 'fixture-only'");
        writer.execute("grant libseat_analytics_reader to online_test_reader");
        reader=new OnlineAnalyticsConfiguration().onlineAnalyticsDataSource(new org.springframework.mock.env.MockEnvironment()
            .withProperty("analytics.url",db.getJdbcUrl()).withProperty("analytics.user","online_test_reader").withProperty("analytics.password","fixture-only"));
    }
    OnlineAnalyticsService service(Instant cutoff) {
        return service(Clock.fixed(cutoff,ZoneId.of("Asia/Shanghai")),id->{ if(!owner.equals(id)) throw new com.libseat.exception.BusinessException(com.libseat.common.ErrorCode.FORBIDDEN); });
    }
    OnlineAnalyticsService service(Clock clock,java.util.function.Consumer<UUID> access) {
        var observed=new OnlineAnalyticsDataSource(reader);
        return new OnlineAnalyticsService(observed,new OnlineAnalyticsConfiguration().onlineAnalyticsTransactionManager(observed),clock,access,new io.micrometer.core.instrument.simple.SimpleMeterRegistry(),20);
    }
    JsonNode document(String name) throws Exception { return json.readTree(new ClassPathResource("analytics-fixtures/"+name).getInputStream()); }
    void reset() { writer.execute("truncate libraries,users cascade"); }
    void load(JsonNode c) {
        reset();
        for(String type:List.of("reservations","waitlists")) for(var r:c.path(type)) {
            UUID l=uuid(r,"library_id"),u=uuid(r,"user_id"),s=uuid(r,"seat_id");
            writer.update("insert into libraries(library_id,name) values(?,?) on conflict do nothing",l,l.toString());
            writer.update("insert into users(user_id,user_no,real_name,password_hash,email,role,status) values(?,?,'fixture','fixture',?,'STUDENT','ACTIVE') on conflict do nothing",u,u.toString().substring(0,20),u+"@fixture.invalid");
            writer.update("insert into seats(seat_id,library_id,seat_no,floor,area,status,qr_token) values(?,?,?,0,'QUIET','AVAILABLE',?) on conflict do nothing",s,l,s.toString().substring(0,20),s.toString());
        }
        // Defer FK insertion ordering without weakening the schema: roots precede children.
        var remaining=new ArrayList<JsonNode>(); c.path("reservations").forEach(remaining::add);
        Set<UUID> inserted=new HashSet<>();
        while(!remaining.isEmpty()) {
            boolean progress=false;
            for(var it=remaining.iterator();it.hasNext();) {
                var r=it.next(); UUID parent=uuid(r,"parent_id"); if(parent!=null && !inserted.contains(parent)) continue;
                writer.update("insert into reservations(reservation_id,parent_id,user_id,seat_id,date,start_time,end_time,status,checkin_at,completed_at) values(?,?,?,?,?,?,?,?::reservation_status,?,?)",
                    uuid(r,"reservation_id"),parent,uuid(r,"user_id"),uuid(r,"seat_id"),LocalDate.parse(r.path("date").asString()),LocalTime.parse(r.path("start_time").asString()),LocalTime.parse(r.path("end_time").asString()),r.path("status").asString(),at(r,"checkin_at"),at(r,"completed_at"));
                inserted.add(uuid(r,"reservation_id"));it.remove();progress=true;
            }
            if(!progress) throw new IllegalArgumentException("Fixture needs invalid-data loader");
        }
        for(var r:c.path("waitlists")) writer.update("insert into waitlists(waitlist_id,user_id,seat_id,date,start_time,end_time,status,expires_at) values(?,?,?,?,?,?,?::waitlist_status,?)",
            uuid(r,"waitlist_id"),uuid(r,"user_id"),uuid(r,"seat_id"),LocalDate.parse(r.path("date").asString()),LocalTime.parse(r.path("start_time").asString()),LocalTime.parse(r.path("end_time").asString()),r.path("status").asString(),at(r,"expires_at"));
    }
    static UUID uuid(JsonNode n,String key) { return n.path(key).isNull()||n.path(key).isMissingNode()?null:UUID.fromString(n.path(key).asString()); }
    static OffsetDateTime at(JsonNode n,String key) { return n.path(key).isNull()?null:OffsetDateTime.parse(n.path(key).asString()); }
    static Query query(JsonNode c) { LocalDate d=LocalDate.parse(c.path("business_date").asString());return new Query(d,d,null,null,null); }
    public void close() {reader.close();db.close();}
}
