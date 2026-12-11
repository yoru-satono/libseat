package com.libseat.repository;

import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.dto.user.UpdateProfileRequest;
import com.libseat.dto.admin.UpdateUserRequest;
import com.libseat.dto.reservation.CreateReservationRequest;
import com.libseat.entity.*;
import com.libseat.service.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

/** Verify committed database state, including writes made after an earlier Row snapshot was read. */
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class CoreWritePersistenceIntegrationTest extends RepositoryTestBase {
 @Autowired JdbcTemplate jdbc;
 @Autowired UserService profiles;
 @Autowired AdminService admin;
 @Autowired AuthService auth;
 @Autowired ReservationService booking;
 @Autowired UserMapper userRows;
 @Autowired PlatformTransactionManager manager;
 @Autowired Clock clock;
 @MockitoBean EmailService email;
 UUID user,reviewer,library,seat;
 @BeforeEach void seed() {
  user=UUID.randomUUID();reviewer=UUID.randomUUID();library=UUID.randomUUID();seat=UUID.randomUUID();
  for(var id:List.of(user,reviewer))jdbc.update("insert into users(user_id,user_no,real_name,password_hash,email,status,role,locked_until,suspended_until,failed_login_count) values(?,?,'probe','fixture',?,'ACTIVE','ADMIN',current_timestamp+interval '1 hour',current_timestamp+interval '1 hour',3)",id,id.toString().substring(0,20),id+"@fixture.invalid");
  jdbc.update("insert into libraries(library_id,name) values(?,'write-probe')",library);
  jdbc.update("insert into seats(seat_id,library_id,seat_no,floor,area) values(?,?,'1',1,'QUIET')",seat,library);
 }
 @AfterEach void cleanup() {
  jdbc.execute("drop trigger if exists libseat_probe_fail on audit_logs");jdbc.execute("drop trigger if exists libseat_probe_fail on notifications");jdbc.execute("drop function if exists libseat_probe_failure()");
  for(var id:List.of(user,reviewer)) {
   jdbc.update("delete from audit_logs where admin_id=?",id);jdbc.update("delete from notifications where user_id=?",id);jdbc.update("delete from email_tokens where user_id=?",id);jdbc.update("delete from reservations where user_id=?",id);
  }
  jdbc.update("delete from seats where seat_id=?",seat);jdbc.update("delete from libraries where library_id=?",library);
  for(var id:List.of(user,reviewer))jdbc.update("delete from users where user_id=?",id);
 }
 @Test void roleAndNullClearsPersistWithoutChangingTheEarlierSnapshot() {
  new TransactionTemplate(manager).executeWithoutResult(s->{
   var old=userRows.findById(user).orElseThrow();assertThat(old.getRole()).isEqualTo(UserRole.ADMIN);
   var change=new UpdateUserRequest();change.setRole(UserRole.STUDENT);change.setStatus(UserStatus.ACTIVE);admin.updateUser(reviewer,user,change);
   assertThat(old.getRole()).isEqualTo(UserRole.ADMIN);
  });
  var stored=userRows.findById(user).orElseThrow();assertThat(stored.getRole()).isEqualTo(UserRole.STUDENT);assertThat(stored.getLockedUntil()).isNull();assertThat(stored.getSuspendedUntil()).isNull();assertThat(stored.getFailedLoginCount()).isZero();
 }
 @Test void emailConfirmationAndProfileFieldsCommitAndClearPendingTarget() {
  jdbc.update("update users set locked_until=null,suspended_until=null where user_id=?",user);
  var request=new UpdateProfileRequest();request.setPhone("123");request.setPreferredLocale("en-US");request.setEmail(user+"@changed.invalid");profiles.updateProfile(user,request);
  String token=jdbc.queryForObject("select token from email_tokens where user_id=? and type='EMAIL_CHANGE'",String.class,user);
  auth.confirmEmailChange(token);
  var stored=userRows.findById(user).orElseThrow();assertThat(stored.getEmail()).isEqualTo(user+"@changed.invalid");assertThat(stored.getPendingEmail()).isNull();assertThat(stored.getPhone()).isEqualTo("123");assertThat(stored.getPreferredLocale()).isEqualTo("en-US");
  assertThat(jdbc.queryForObject("select used_at is not null from email_tokens where token=?",Boolean.class,token)).isTrue();
 }
 void failure(String table) {
  jdbc.execute("create function libseat_probe_failure() returns trigger language plpgsql as $$ begin raise exception 'injected write failure'; end $$");
  // The table name is a fixed test choice, never user input.
  jdbc.execute("create trigger libseat_probe_fail before insert on "+table+" for each row execute function libseat_probe_failure()");
 }
 @Test void auditFailureRollsBackAdminUserChange() {
  failure("audit_logs");var request=new UpdateUserRequest();request.setRole(UserRole.STUDENT);
  assertThatThrownBy(()->admin.updateUser(reviewer,user,request)).isInstanceOf(org.springframework.dao.DataAccessException.class);
  assertThat(userRows.findById(user).orElseThrow().getRole()).isEqualTo(UserRole.ADMIN);
 }
 @Test void notificationFailureRollsBackReservationInsert() {
  jdbc.update("update users set locked_until=null,suspended_until=null where user_id=?",user);failure("notifications");
  var request=new CreateReservationRequest();request.setSeatId(seat);request.setDate(LocalDate.now(clock).plusDays(1));request.setStartTime(LocalTime.of(10,0));request.setEndTime(LocalTime.of(11,0));
  assertThatThrownBy(()->booking.createReservation(user,request)).isInstanceOf(org.springframework.dao.DataAccessException.class);
  assertThat(jdbc.queryForObject("select count(*) from reservations where user_id=?",Integer.class,user)).isZero();
 }
}
