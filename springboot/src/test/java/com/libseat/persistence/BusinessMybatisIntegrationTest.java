package com.libseat.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.libseat.entity.*;
import com.libseat.persistence.probe.*;
import com.libseat.persistence.probe.ProbeModels.*;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.apache.ibatis.session.*;
import org.junit.jupiter.api.*;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false","ai.enabled=false","ai.knowledge.enabled=false","analytics.enabled=false"})
@Import(BusinessMybatisIntegrationTest.Mappers.class)
class BusinessMybatisIntegrationTest {
    @TestConfiguration(proxyBeanMethods=false)
    @MapperScan(basePackages="com.libseat.persistence.probe",sqlSessionTemplateRef="businessSqlSessionTemplate")
    static class Mappers {}
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17-alpine")
        .withCreateContainerCmdModifier(c -> c.withName("libseat-test-mybatis-"+UUID.randomUUID().toString().substring(0,8)))
        .withInitScript("db/init/01_schema.sql");
    static {
        DB.start();
        try(var c=DriverManager.getConnection(DB.getJdbcUrl(),DB.getUsername(),DB.getPassword());var s=c.createStatement()) {
            s.execute("create role probe_reader login password 'fixture-only'");
            s.execute("grant usage on schema public to probe_reader");
            s.execute("grant select on all tables in schema public to probe_reader");
        } catch(SQLException e) { throw new ExceptionInInitializerError(e); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl); r.add("spring.datasource.username",DB::getUsername); r.add("spring.datasource.password",DB::getPassword);
        r.add("analytics.url",DB::getJdbcUrl); r.add("analytics.user",()->"probe_reader"); r.add("analytics.password",()->"fixture-only");
    }
    @Autowired UserProbeMapper users;
    @Autowired NotificationProbeMapper notifications;
    @Autowired AuditLogProbeMapper audit;
    @Autowired WaitlistEventProbeMapper events;

    @Autowired JdbcTemplate jdbc;
    @Autowired @Qualifier("transactionManager") PlatformTransactionManager manager;
    @Autowired @Qualifier("businessSqlSessionFactory") SqlSessionFactory factory;
    @Autowired @Qualifier("dataSource") DataSource source;
    @Autowired org.springframework.context.ApplicationContext context;
    TransactionTemplate tx;
    @BeforeEach void prepare() { tx=new TransactionTemplate(manager); jdbc.execute("truncate users,libraries cascade"); }
    UserRow row() {
        var u=new UserRow();u.setId(UUID.randomUUID());u.setUserNo(u.getId().toString().substring(0,20));u.setRealName("probe");
        u.setEmail(u.getId()+"@fixture.invalid");u.setPasswordHash("fixture");u.setRole(UserRole.STUDENT);u.setStatus(UserStatus.ACTIVE);return u;
    }
    @Test void wiringAndReadOnlyIsolation() {
        assertThat(context.containsBean("entityManagerFactory")).isFalse();
        assertThat(factory.getConfiguration().getEnvironment().getDataSource()).isSameAs(source);
        assertThat(manager).isInstanceOf(org.springframework.jdbc.support.JdbcTransactionManager.class);
        assertThat(((org.springframework.jdbc.support.JdbcTransactionManager)manager).getDataSource()).isSameAs(source);
        assertThat(factory.getConfiguration().getLocalCacheScope()).isEqualTo(LocalCacheScope.STATEMENT);
        assertThat(factory.getConfiguration().isCacheEnabled()).isFalse();
        assertThat(factory.getConfiguration().getDefaultExecutorType()).isEqualTo(ExecutorType.SIMPLE);
        if(context.containsBean("onlineAnalyticsDataSource")) {
            var reader=context.getBean("onlineAnalyticsDataSource",HikariDataSource.class);
            assertThat(reader).isNotSameAs(source);
            var read=new JdbcTemplate(reader); assertThat(read.queryForObject("select current_user",String.class)).isEqualTo("probe_reader");
            assertThatThrownBy(()->read.update("insert into libraries(name) values('forbidden')")).isInstanceOf(org.springframework.dao.DataAccessException.class);
            var observed=context.getBean("onlineAnalyticsObservedDataSource");
            assertThat(context.getBean("onlineAnalyticsTransactionManager",org.springframework.jdbc.datasource.DataSourceTransactionManager.class).getDataSource()).isSameAs(observed);
        }
    }
    @Test void generatedCrudPaginationAndNullUpdates() {
        var u=row();users.insert(u);
        var stored=users.selectById(u.getId());assertThat(stored.getId()).isEqualTo(u.getId());assertThat(stored.getCreatedAt()).isNotNull();
        assertThat(jdbc.queryForObject("select pg_typeof(user_id)::text from users where user_id=?",String.class,u.getId())).isEqualTo("uuid");
        var at=OffsetDateTime.parse("2026-12-10T08:30:00.123456+08:00");
        users.update(null,Wrappers.<UserRow>lambdaUpdate().eq(UserRow::getId,u.getId()).set(UserRow::getLockedUntil,at).set(UserRow::getPendingEmail,"next@fixture.invalid"));
        assertThat(users.selectById(u.getId()).getLockedUntil().toInstant()).isEqualTo(at.toInstant());
        users.update(null,Wrappers.<UserRow>lambdaUpdate().eq(UserRow::getId,u.getId()).set(UserRow::getLockedUntil,null).set(UserRow::getPendingEmail,null));
        stored=users.selectById(u.getId());assertThat(stored.getLockedUntil()).isNull();assertThat(stored.getPendingEmail()).isNull();assertThat(stored.getEmail()).isEqualTo(u.getEmail());
        assertThat(stored.getUpdatedAt()).isAfterOrEqualTo(stored.getCreatedAt());
        for(int i=0;i<104;i++) users.insert(row());
        var q=Wrappers.<UserRow>lambdaQuery().eq(UserRow::getRole,UserRole.STUDENT).in(UserRow::getStatus,List.of(UserStatus.ACTIVE)).orderByAsc(UserRow::getUserNo);
        var page=users.selectPage(new Page<UserRow>(1,101),q);assertThat(page.getTotal()).isEqualTo(105);assertThat(page.getRecords()).hasSize(100);
        assertThat(page.getRecords()).extracting(UserRow::getUserNo).isSorted();
        assertThat(users.selectPage(new Page<UserRow>(20,10),q).getRecords()).isEmpty();
        users.update(null,Wrappers.<UserRow>lambdaUpdate().eq(UserRow::getId,u.getId()).set(UserRow::getStatus,UserStatus.SUSPENDED));
        assertThat(users.selectById(u.getId()).getStatus()).isEqualTo(UserStatus.SUSPENDED);
        assertThat(users.deleteById(u.getId())).isEqualTo(1);assertThat(users.selectById(u.getId())).isNull();
    }
    @Test void jsonbIdentityAndTextEnums() {
        var u=row();users.insert(u);
        var n=new NotificationRow();n.setId(UUID.randomUUID());n.setUserId(u.getId());n.setType(NotificationType.SYSTEM);n.setTitle("probe");n.setContent("probe");n.setTemplateArgs(Map.of("name","中文"));notifications.insert(n);
        assertThat(notifications.selectById(n.getId()).getTemplateArgs()).isEqualTo(n.getTemplateArgs());
        assertThat(jdbc.queryForObject("select pg_typeof(template_args)::text from notifications where notification_id=?",String.class,n.getId())).isEqualTo("jsonb");
        notifications.update(null,Wrappers.<NotificationRow>lambdaUpdate().eq(NotificationRow::getId,n.getId()).set(NotificationRow::getTemplateArgs,Map.of("name","updated"),"typeHandler="+StringMapJsonbTypeHandler.class.getName()));
        assertThat(notifications.selectById(n.getId()).getTemplateArgs()).containsEntry("name","updated");
        notifications.update(null,Wrappers.<NotificationRow>lambdaUpdate().eq(NotificationRow::getId,n.getId()).set(NotificationRow::getTemplateArgs,null));
        assertThat(notifications.selectById(n.getId()).getTemplateArgs()).isNull();
        notifications.update(null,Wrappers.<NotificationRow>lambdaUpdate().eq(NotificationRow::getId,n.getId()).set(NotificationRow::getTemplateArgs,Map.of(),"typeHandler="+StringMapJsonbTypeHandler.class.getName()));
        assertThat(notifications.selectById(n.getId()).getTemplateArgs()).isEmpty();
        var a=new AuditLogRow();a.setAdminId(u.getId());a.setActionType("PROBE");a.setTargetType("user");a.setTargetId(u.getId().toString());a.setDetail(Map.of("nested",Map.of("count",2),"list",List.of(true,"中文")));audit.insert(a);
        assertThat(jdbc.queryForObject("select pg_typeof(detail)::text from audit_logs where log_id=?",String.class,a.getId())).isEqualTo("jsonb");
        assertThat(a.getId()).isPositive();assertThat(audit.selectById(a.getId()).getDetail()).isEqualTo(a.getDetail());assertThat(audit.selectById(a.getId()).getCreatedAt()).isNotNull();
        UUID library=UUID.randomUUID(),seat=UUID.randomUUID(),wait=UUID.randomUUID();
        jdbc.update("insert into libraries(library_id,name) values(?,'probe')",library);
        jdbc.update("insert into seats(seat_id,library_id,seat_no,floor,area) values(?,?,'1',1,'QUIET')",seat,library);
        jdbc.update("insert into waitlists(waitlist_id,user_id,seat_id,date,start_time,end_time,expires_at) values(?,?,?,current_date,'09:00','10:00',current_timestamp+interval '1 hour')",wait,u.getId(),seat);
        var e=new WaitlistEventRow();e.setId(UUID.randomUUID());e.setWaitlistId(wait);e.setOccurredAt(OffsetDateTime.now().withNano(123456000));e.setToStatus(WaitlistStatus.WAITING);e.setEventType(WaitlistEventType.CREATED);events.insert(e);
        var read=events.selectById(e.getId());assertThat(read.getFromStatus()).isNull();assertThat(read.getToStatus()).isEqualTo(WaitlistStatus.WAITING);assertThat(read.getOccurredAt().toInstant()).isEqualTo(e.getOccurredAt().toInstant());
        assertThat(jdbc.queryForObject("select pg_typeof(to_status)::text from waitlist_events where event_id=?",String.class,e.getId())).isEqualTo("character varying");
        assertThat(events.selectCount(Wrappers.<WaitlistEventRow>lambdaQuery().eq(WaitlistEventRow::getToStatus,WaitlistStatus.WAITING))).isEqualTo(1);
    }
    @Test void allNineNativeEnumsAndNulls() throws Exception {
        Map<Class<? extends Enum<?>>,String> types=new LinkedHashMap<>();types.put(UserRole.class,"user_role");types.put(UserStatus.class,"user_status");types.put(SeatArea.class,"seat_area");types.put(SeatStatus.class,"seat_status_t");types.put(ReservationStatus.class,"reservation_status");types.put(WaitlistStatus.class,"waitlist_status");types.put(TokenType.class,"token_type");types.put(ChangeRequestStatus.class,"change_req_status");types.put(NotificationType.class,"notification_type");
        try(var c=source.getConnection()) {
            for(var entry:types.entrySet()) checkEnum(c,entry.getKey(),entry.getValue());
        }
    }
    private <E extends Enum<E>> void checkEnum(Connection c,Class<?> raw,String sqlType) throws Exception {
        @SuppressWarnings("unchecked") Class<E> type=(Class<E>)raw;
        var handler=factory.getConfiguration().getTypeHandlerRegistry().getTypeHandler(type);
        assertThat(handler).isInstanceOf(PostgresEnumTypeHandler.class);
        try(var ps=c.prepareStatement("select cast(? as "+sqlType+") as value")) {
            for(E value:type.getEnumConstants()) { handler.setParameter(ps,1,value,org.apache.ibatis.type.JdbcType.OTHER);try(var rs=ps.executeQuery()) {rs.next();assertThat(handler.getResult(rs,"value")).isEqualTo(value);} }
            handler.setParameter(ps,1,null,org.apache.ibatis.type.JdbcType.OTHER);try(var rs=ps.executeQuery()){rs.next();assertThat(handler.getResult(rs,1)).isNull();}
        }
    }
    @Test void sharedMapperAndJdbcCommitAndRollback() {
        UUID committed=writeThree(false);assertThat(jdbc.queryForObject("select count(*) from users",Integer.class)).isEqualTo(3);
        assertThat(users.selectById(committed)).isNotNull();
        jdbc.execute("truncate users cascade");
        assertThatThrownBy(()->writeThree(true)).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("select count(*) from users",Integer.class)).isZero();
    }
    UUID writeThree(boolean fail) {
        return tx.execute(status->{
            var entity=row();var id=UUID.randomUUID();entity.setUserNo(id.toString().substring(0,20));entity.setEmail(id+"@fixture.invalid");entity.setRealName("mapper");entity.setPasswordHash("fixture");users.insert(entity);
            var u=row();users.insert(u);
            UUID third=UUID.randomUUID();jdbc.update("insert into users(user_id,user_no,real_name,password_hash,email) values(?,?,'jdbc','fixture',?)",third,third.toString().substring(0,20),third+"@fixture.invalid");
            assertThat(users.connectionId()).isEqualTo(jdbc.queryForObject("select pg_backend_pid()",Integer.class));
            assertThat(jdbc.queryForObject("select count(*) from users",Integer.class)).isEqualTo(3);
            if(fail) throw new IllegalStateException("rollback probe");return u.getId();
        });
    }
    @Test void jdbcWritesAreNotHiddenBySessionCache() {
        var u=row();users.insert(u);
        tx.executeWithoutResult(status->{assertThat(users.selectById(u.getId()).getRealName()).isEqualTo("probe");jdbc.update("update users set real_name='changed' where user_id=?",u.getId());assertThat(users.selectById(u.getId()).getRealName()).isEqualTo("changed");});
    }
    @Test void competingLockWaitsAndReadsCommittedValue() throws Exception {
        var u=row();users.insert(u);var firstLocked=new CountDownLatch(1);var release=new CountDownLatch(1);var secondPid=new AtomicInteger();
        try(var executor=Executors.newFixedThreadPool(2)) {
            var first=executor.submit(()->tx.execute(s->{users.lock(u.getId());firstLocked.countDown();try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("release timeout");}catch(InterruptedException e){throw new RuntimeException(e);}users.update(null,Wrappers.<UserRow>lambdaUpdate().eq(UserRow::getId,u.getId()).set(UserRow::getRealName,"committed"));return true;}));
            assertThat(firstLocked.await(10,TimeUnit.SECONDS)).isTrue();
            var second=executor.submit(()->tx.execute(s->{users.selectById(u.getId());secondPid.set(users.connectionId());return users.lock(u.getId()).getRealName();}));
            try {
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);boolean waiting=false;
                while(System.nanoTime()<deadline) {if(secondPid.get()!=0 && Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from pg_stat_activity where pid=? and wait_event_type='Lock')",Boolean.class,secondPid.get()))){waiting=true;break;}Thread.sleep(20);}
                assertThat(waiting).as("PostgreSQL confirms the second connection is waiting for a lock").isTrue();assertThat(second.isDone()).isFalse();
            } finally {release.countDown();}
            assertThat(first.get(10,TimeUnit.SECONDS)).isTrue();assertThat(second.get(10,TimeUnit.SECONDS)).isEqualTo("committed");
        } finally {release.countDown();}
    }
    @Autowired com.libseat.persistence.mapper.EmailTokenMapper tokenWrites;
    @Autowired com.libseat.persistence.mapper.ReservationMapper reservationWrites;
    @Autowired com.libseat.persistence.mapper.WaitlistMapper waitlistWrites;
    @Test void schedulerSelectsIdsAndPreservesStrictTokenCleanupBoundary() {
        var u=row();users.insert(u);
        UUID library=UUID.randomUUID(),seat=UUID.randomUUID();
        jdbc.update("insert into libraries(library_id,name) values(?,?)",library,library.toString());
        jdbc.update("insert into seats(seat_id,library_id,seat_no,floor,area) values(?,?,'1',1,'QUIET')",seat,library);
        var day=LocalDate.of(2026,12,10);var now=day.atStartOfDay().atOffset(ZoneOffset.UTC);
        UUID active=UUID.randomUUID(),future=UUID.randomUUID(),done=UUID.randomUUID();
        for(var id:List.of(active,future,done))jdbc.update("insert into reservations(reservation_id,user_id,seat_id,date,start_time,end_time,status) values(?,?,?,?,'10:00','11:00',?::reservation_status)",id,u.getId(),seat,id.equals(future)?day.plusDays(1):day,id.equals(done)?"COMPLETED":"ACTIVE");
        assertThat(reservationWrites.expiryIds(day)).containsExactly(active);
        UUID due=UUID.randomUUID(),later=UUID.randomUUID();
        for(var id:List.of(due,later))jdbc.update("insert into waitlists(waitlist_id,user_id,seat_id,date,start_time,end_time,expires_at) values(?,?,?,?,'10:00','11:00',?)",id,u.getId(),seat,day,id.equals(due)?now:now.plusSeconds(1));
        assertThat(waitlistWrites.expiryIds(now)).containsExactly(due);
        UUID expired=UUID.randomUUID(),boundary=UUID.randomUUID(),used=UUID.randomUUID();
        for(var id:List.of(expired,boundary,used))jdbc.update("insert into email_tokens(token_id,user_id,token,type,expires_at,used_at) values(?,?,?,'ACTIVATION',?,?)",id,u.getId(),id.toString(),id.equals(boundary)?now:now.minusSeconds(1),id.equals(used)?now:null);
        tokenWrites.deleteExpired(now);
        assertThat(tokenWrites.findById(expired)).isEmpty();assertThat(tokenWrites.findById(boundary)).isPresent();assertThat(tokenWrites.findById(used)).isPresent();
    }
}
