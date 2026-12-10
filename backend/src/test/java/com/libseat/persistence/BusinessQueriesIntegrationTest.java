package com.libseat.persistence;

import com.libseat.common.*;
import com.libseat.entity.*;
import com.libseat.persistence.mapper.*;
import com.libseat.persistence.query.*;
import com.libseat.service.*;
import com.libseat.repository.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false","ai.enabled=false","ai.knowledge.enabled=false","analytics.enabled=false","logging.level.com.libseat=WARN"})
@Import(BusinessQueriesIntegrationTest.Time.class)
class BusinessQueriesIntegrationTest {
    @TestConfiguration(proxyBeanMethods=false) static class Time {
        @Bean @Primary Clock queryClock() {return Clock.fixed(Instant.parse("2026-12-10T01:00:00Z"),ZoneId.of("Asia/Shanghai"));}
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {BusinessMybatisIntegrationTest.properties(r);}
    @Intercepts(@Signature(type=StatementHandler.class,method="prepare",args={java.sql.Connection.class,Integer.class}))
    static class Counter implements Interceptor {
        final AtomicInteger count=new AtomicInteger();
        @Override public Object intercept(Invocation invocation)throws Throwable {count.incrementAndGet();return invocation.proceed();}
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired CatalogQueries catalog;
    @Autowired ReservationQueries reservations;
    @Autowired ActivityQueries activity;
    @Autowired AccountQueries accounts;
    @Autowired ReservationService booking;
    @Autowired LibraryService libraryService;
    @Autowired ReservationRepository oldReservations;
    @Autowired @Qualifier("businessSqlSessionFactory") SqlSessionFactory factory;
    Counter counter;
    UUID owner,library,seat,root;
    @BeforeEach void seed() {
        counter=factory.getConfiguration().getInterceptors().stream().filter(Counter.class::isInstance).map(Counter.class::cast).findFirst().orElseGet(()->{var c=new Counter();factory.getConfiguration().addInterceptor(c);return c;});
        jdbc.execute("truncate users,libraries cascade");
        jdbc.execute("insert into system_rules default values");
        owner=UUID.randomUUID();library=UUID.randomUUID();seat=UUID.randomUUID();root=UUID.randomUUID();
        jdbc.update("insert into users(user_id,user_no,real_name,password_hash,email,status,role) values(?,'S_A1','Mixed Name','fixture','query@fixture.invalid','ACTIVE','ADMIN')",owner);
        jdbc.update("insert into libraries(library_id,name) values(?,'馆')",library);
        jdbc.update("insert into seats(seat_id,library_id,seat_no,floor,area,has_power) values(?,?,'1',1,'QUIET',true)",seat,library);
        jdbc.update("insert into reservations(reservation_id,user_id,seat_id,date,start_time,end_time,status) values(?,?,?,'2026-12-10','09:00','10:00','ACTIVE')",root,owner,seat);
    }
    @Test void allElevenRowMappingsUseExistingColumns() {
        for(Class<?> type:List.of(UserMapper.class,LibraryMapper.class,SeatMapper.class,ReservationMapper.class,WaitlistMapper.class,WaitlistEventMapper.class,EmailTokenMapper.class,SystemRulesMapper.class,UserChangeRequestMapper.class,NotificationMapper.class,AuditLogMapper.class)) {
            var mapper=(com.baomidou.mybatisplus.core.mapper.BaseMapper<?>) org.springframework.test.util.AopTestUtils.getUltimateTargetObject(context.getBean(type));
            mapper.selectList(com.baomidou.mybatisplus.core.toolkit.Wrappers.emptyWrapper());
        }
    }
    @Autowired org.springframework.context.ApplicationContext context;
    @Test void seatsFilterBeforePagingAndAdjacentIntervalsRemainFree() {
        UUID free=UUID.randomUUID();jdbc.update("insert into seats(seat_id,library_id,seat_no,floor,area) values(?,?,'2',1,'QUIET')",free,library);
        counter.count.set(0);var page=catalog.seats(library,(short)1,SeatArea.QUIET,null,null,null,LocalDate.of(2026,12,10),LocalTime.of(9,30),LocalTime.of(10,30),true,false,null,1,1);
        assertThat(page.total()).isEqualTo(1);assertThat(page.items().getFirst().id()).isEqualTo(free);assertThat(page.items().getFirst().availableForPeriod()).isTrue();assertThat(counter.count.get()).isLessThanOrEqualTo(2);
        var adjacent=catalog.seats(null,null,null,null,null,null,LocalDate.of(2026,12,10),LocalTime.of(10,0),LocalTime.of(11,0),true,false,null,1,20);assertThat(adjacent.total()).isEqualTo(2);
        var all=catalog.seats(null,null,null,null,null,null,null,null,null,true,false,null,1,20);assertThat(all.items()).allSatisfy(s->assertThat(s.availableForPeriod()).isNull());
        assertThatThrownBy(()->catalog.seats(null,null,null,null,null,null,null,null,null,true,false,null,0,20)).hasFieldOrPropertyWithValue("errorCode",ErrorCode.PARAM_INVALID);
    }
    @Test void reservationProjectionMatchesJpaAndHasBoundedQueries() {
        var old=booking.getReservation(owner,root);counter.count.set(0);
        var page=reservations.personal(owner,null,null,null,1,20);assertThat(page.items()).containsExactly(old);int small=counter.count.get();assertThat(small).isLessThanOrEqualTo(7);
        jdbc.update("insert into reservations(user_id,seat_id,date,start_time,end_time,status) select ?,?,'2026-12-10','09:00','10:00','ACTIVE' from generate_series(1,99)",owner,seat);
        counter.count.set(0);var large=reservations.personal(owner,null,null,null,1,100);assertThat(large.items()).hasSize(100);assertThat(counter.count.get()).isEqualTo(small);
        assertThat(reservations.personal(owner,null,null,null,50,20).items()).isEmpty();
        assertThatThrownBy(()->reservations.personal(owner,null,null,null,1,101)).hasFieldOrPropertyWithValue("errorCode",ErrorCode.PARAM_INVALID);
    }
    @Test void renewalChildAndSuspensionMatchJpaCapabilities() {
        jdbc.update("update reservations set status='CHECKED_IN',end_time='09:10' where reservation_id=?",root);
        assertThat(reservations.personal(owner,null,null,null,1,20).items()).containsExactly(booking.getReservation(owner,root));
        UUID child=UUID.randomUUID();jdbc.update("insert into reservations(reservation_id,user_id,seat_id,date,start_time,end_time,status,parent_id) values(?,?,?,'2026-12-10','09:10','10:00','CHECKED_IN',?)",child,owner,seat,root);
        jdbc.update("update users set status='SUSPENDED' where user_id=?",owner);
        var results=reservations.personal(owner,null,null,null,1,20).items();for(var result:results)assertThat(result).isEqualTo(booking.getReservation(owner,result.id()));
        assertThat(results).allSatisfy(r->assertThat(r.canRenew()).isFalse());
    }
    @Test void notificationsRequestsRulesAndAuditPreserveContent() {
        UUID n=UUID.randomUUID();jdbc.update("insert into notifications(notification_id,user_id,type,title,content,template_id,template_args) values(?,?,'SYSTEM','old','正文','unknown','{}'::jsonb)",n,owner);
        counter.count.set(0);assertThat(activity.notifications(owner,false,1,20).items().getFirst().content()).isEqualTo("正文");assertThat(counter.count.get()).isLessThanOrEqualTo(4);assertThat(activity.unread(owner)).isEqualTo(1);
        jdbc.update("insert into user_change_requests(user_id,field_name,old_value,new_value) values(?,'department',null,'new')",owner);
        assertThat(accounts.requests(owner,1,20).items().getFirst().oldValue()).isNull();assertThat(accounts.pending(1,20).items().getFirst().realName()).isEqualTo("Mixed Name");
        assertThat(accounts.users(null,null," mixed ",1,20).total()).isEqualTo(1);assertThat(accounts.users(null,null,"S_A%",1,20).total()).isEqualTo(1);
        assertThat(catalog.rules(library).libraryId()).isNull();assertThat(catalog.libraries()).isEqualTo(libraryService.listLibraries());
        jdbc.update("insert into audit_logs(admin_id,action_type,target_type,target_id,detail) values(?,'TEST','user',?,'{\"nested\":{\"x\":1}}'::jsonb)",owner,owner.toString());
        counter.count.set(0);var audit=activity.audit(owner,"user",owner.toString(),null,null,1,20);assertThat(audit.items().getFirst().detail()).containsKey("nested");assertThat(counter.count.get()).isLessThanOrEqualTo(4);
    }
    @Test void exportKeepsFiveThousandLimitIndependentOfPagination() {
        jdbc.update("insert into reservations(user_id,seat_id,date,start_time,end_time,status) select ?,?,'2026-12-10','09:00','10:00','CANCELLED' from generate_series(1,4999)",owner,seat);
        assertThat(reservations.adminExport(null,null,null,null)).hasSize(5000);
        assertThat(reservations.personalExport(owner,null,null,null)).hasSize(5000);
        jdbc.update("insert into reservations(user_id,seat_id,date,start_time,end_time) values(?,?,'2026-12-10','10:00','11:00')",owner,seat);
        assertThatThrownBy(()->reservations.adminExport(null,null,null,null)).hasFieldOrPropertyWithValue("errorCode",ErrorCode.EXPORT_LIMIT_EXCEEDED);
        assertThatThrownBy(()->reservations.personalExport(owner,null,null,null)).hasFieldOrPropertyWithValue("errorCode",ErrorCode.EXPORT_LIMIT_EXCEEDED);
    }
    @Test void waitlistAssemblyHasConstantQueryCountAndPreservesOffer() {
        jdbc.update("insert into waitlists(user_id,seat_id,date,start_time,end_time,status,offered_start_time,offered_end_time,expires_at) values(?,?,'2026-12-10','09:00','11:00','NOTIFIED','09:30','10:30','2026-12-10T09:35:00+08:00')",owner,seat);
        counter.count.set(0);var one=activity.waitlists(owner,WaitlistStatus.NOTIFIED,1,100);int small=counter.count.get();assertThat(small).isLessThanOrEqualTo(4);
        assertThat(one.items().getFirst().offeredStartTime()).isEqualTo(LocalTime.of(9,30));assertThat(one.items().getFirst().libraryName()).isEqualTo("馆");
        jdbc.update("insert into waitlists(user_id,seat_id,date,start_time,end_time,status,expires_at) select ?,?,'2026-12-10','09:00','11:00','NOTIFIED','2026-12-10T09:35:00+08:00' from generate_series(1,99)",owner,seat);
        counter.count.set(0);assertThat(activity.waitlists(owner,WaitlistStatus.NOTIFIED,1,100).items()).hasSize(100);assertThat(counter.count.get()).isEqualTo(small);
        assertThat(activity.waitlists(owner,WaitlistStatus.WAITING,1,20).items()).isEmpty();
    }
    @Test void bilingualTextAndLibraryRulesUseTheSameProjectionSemantics() {
        jdbc.update("insert into notifications(user_id,type,title,content,template_id,template_args) values(?,'ACCOUNT_LOCKED','old','旧正文','ACCOUNT_LOCKED:v1','{\"attempts\":\"5\",\"minutes\":\"30\"}'::jsonb)",owner);
        String zh=Messages.withLocale(Locale.SIMPLIFIED_CHINESE,()->activity.notifications(owner,null,1,20).items().getFirst().content());
        String en=Messages.withLocale(Locale.US,()->activity.notifications(owner,null,1,20).items().getFirst().content());assertThat(zh).isNotEqualTo(en);assertThat(en).contains("30");
        jdbc.update("update reservations set status='CANCELLED',cancel_reason_type='ADMIN',cancel_reason='old' where reservation_id=?",root);
        Messages.withLocale(Locale.US,()->assertThat(reservations.personal(owner,null,null,null,1,20).items()).containsExactly(booking.getReservation(owner,root)));
        jdbc.update("insert into system_rules(library_id,checkin_early_minutes,checkin_late_minutes) values(?,20,5)",library);
        assertThat(catalog.rules(library).libraryId()).isEqualTo(library);assertThat(catalog.rules(library).checkinEarlyMinutes()).isEqualTo((short)20);
        assertThatThrownBy(()->catalog.rules(UUID.randomUUID())).hasFieldOrPropertyWithValue("errorCode",ErrorCode.RESOURCE_NOT_FOUND);
    }

}
