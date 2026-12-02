package com.libseat.ai.action;

import com.libseat.common.Messages;

import com.libseat.ai.AiProperties;
import com.libseat.common.*;
import com.libseat.dto.reservation.*;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import com.libseat.repository.UserRepository;
import com.libseat.service.*;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.function.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** No model calls here. Business writes and the durable receipt share the existing JPA transaction. */
@Service
public class AiActionService {
    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final SeatService seats;
    private final ReservationService reservations;
    private final BookingLocks locks;
    private final Clock clock;
    private final AiProperties properties;
    private final MeterRegistry meters;
    private final TransactionTemplate transaction;
    private final ObjectMapper json = new ObjectMapper();
    @PersistenceContext private EntityManager em;
    private record Stored(UUID owner, boolean administrator, String hash, AiActionView view) {}

    public AiActionService(JdbcTemplate jdbc, UserRepository users, SeatService seats, ReservationService reservations,
            BookingLocks locks, Clock clock, AiProperties properties, MeterRegistry meters,
            @Qualifier("transactionManager") PlatformTransactionManager manager) {
        this.jdbc=jdbc; this.users=users; this.seats=seats; this.reservations=reservations; this.locks=locks;
        this.clock=clock; this.properties=properties; this.meters=meters;
        transaction = new TransactionTemplate(manager); transaction.setTimeout(10);
    }
    public AiActionView prepare(UUID owner, UserRole expectedRole, UUID conversation, UUID request, UUID source,
            AiActionSelection selection, BooleanSupplier active) {
        requireEnabled();
        return run(() -> {
            var user = lockUser(owner); requireLogin(user);
            require((user.getRole()==UserRole.ADMIN)==(expectedRole==UserRole.ADMIN), Messages.message("aiActionService.message"));
            requireActive(active);
            var target = inspect(owner, selection, true);
            String encoded = json.writeValueAsString(target), hash = com.libseat.ai.knowledge.KnowledgeCatalog.hash(encoded);
            var previous = jdbc.query("select * from ai_actions where owner_id=? and conversation_id=? and status='PENDING' for update",
                    this::map, owner, conversation);
            for (var stored : previous) {
                var view = normalize(stored, user.getRole());
                if (view.status().equals("PENDING") && stored.administrator()==(user.getRole()==UserRole.ADMIN)
                        && view.type().equals(selection.type()) && stored.hash().equals(hash)) return view;
                if (view.status().equals("PENDING")) finish(view.id(), "CANCELLED", null, failure("aiActionService.message2"));
            }
            UUID id = UUID.randomUUID(); Instant now = clock.instant(), expires = now.plusSeconds(300);
            jdbc.update("""
                    insert into ai_actions(action_id,owner_id,conversation_id,source_request_id,source_result_id,action_type,status,
                    administrator,target,target_hash,created_at,expires_at) values(?,?,?,?,?,?,'PENDING',?,?::jsonb,?,?,?)
                    """, id, owner, conversation, request, source, selection.type(), user.getRole()==UserRole.ADMIN, encoded, hash,
                    java.sql.Timestamp.from(now), java.sql.Timestamp.from(expires));
            requireActive(active);
            meters.counter("libseat.ai.actions", "operation", "prepare", "outcome", "pending").increment();
            return load(owner,id).view();
        });
    }
    public AiActionView confirm(UUID owner, UUID id) {
        requireEnabled();
        try {
            return run(() -> {
                var user = lockUser(owner); requireLogin(user);
                var stored = load(owner,id); var view = normalize(stored, user.getRole());
                if (!view.status().equals("PENDING")) return view;
                var target = view.target();
                locks.acquire(owner, target.seat().id());
                var selection = new AiActionSelection(view.type(), target.seat().id(), target.reservationId(), target.date(), target.startTime(), target.endTime());
                var current = inspect(owner, selection, false);
                require(stored.hash().equals(com.libseat.ai.knowledge.KnowledgeCatalog.hash(json.writeValueAsString(current))), Messages.message("aiActionService.message3"));
                ReservationResponse result;
                if (view.type().equals("CREATE")) result = reservations.createReservation(owner, createRequest(target));
                else { reservations.cancelReservation(owner, target.reservationId(), null); result = reservations.getReservation(owner, target.reservationId()); }
                em.flush();
                finish(id, "SUCCEEDED", result, null);
                meters.counter("libseat.ai.actions", "operation", "confirm", "outcome", "succeeded").increment();
                return load(owner,id).view();
            });
        } catch (BusinessException rejected) {
            // The reservation transaction has rolled back before its failure is recorded.
            return run(() -> {
                var user = lockUser(owner); var view = normalize(load(owner,id), user.getRole());
                if (view.status().equals("PENDING")) {
                    finish(id, "FAILED", null, new AiActionView.Failure(rejected.getErrorCode().getCode(), rejected.getMessage(), rejected.getReason(), rejected.getDetails(), rejected.getTemplateId(), rejected.getTemplateArgs()==null?null:java.util.Arrays.asList(rejected.getTemplateArgs())));
                    meters.counter("libseat.ai.actions", "operation", "confirm", "outcome", "failed").increment();
                }
                return load(owner,id).view();
            });
        }
    }
    public AiActionView get(UUID owner, UUID id) {
        return run(() -> { var user=lockUser(owner); return normalize(load(owner,id), user.getRole()); });
    }
    public AiActionView dismiss(UUID owner, UUID id) {
        return run(() -> {
            var user=lockUser(owner); var view=normalize(load(owner,id),user.getRole());
            if (view.status().equals("PENDING")) finish(id,"CANCELLED",null,failure("aiActionService.message4"));
            return load(owner,id).view();
        });
    }
    public void closeConversation(UUID owner, UUID conversation) {
        run(() -> {
            lockUser(owner);
            jdbc.update("update ai_actions set status='CANCELLED',completed_at=?,error=?::jsonb where owner_id=? and conversation_id=? and status='PENDING'",
                    java.sql.Timestamp.from(clock.instant()),encodeFailure(failure("aiActionService.message5")),owner,conversation);
            return null;
        });
    }
    public List<AiActionView> history(UUID owner, UserRole role, UUID conversation) {
        return jdbc.query("select * from ai_actions where owner_id=? and conversation_id=? order by created_at desc,action_id desc limit 10",
                this::map, owner,conversation).stream().map(s -> projected(s,role)).toList().reversed();
    }
    private AiActionView.Target inspect(UUID owner, AiActionSelection selection, boolean preview) {
        var seat = seats.getSeat(selection.seatId());
        if (selection.type().equals("CREATE")) {
            if (preview) reservations.validateCreateReservation(owner,createRequest(new AiActionView.Target(AiActionView.Seat.from(seat),null,
                    selection.date(),selection.startTime(),selection.endTime())));
        } else {
            var reservation=reservations.getReservation(owner,selection.reservationId());
            require(reservation.seatId().equals(selection.seatId()) && reservation.date().equals(selection.date())
                    && reservation.startTime().equals(selection.startTime()) && reservation.endTime().equals(selection.endTime()),Messages.message("aiActionService.message6"));
            if (preview && !reservation.canCancel()) throw new BusinessException(reservation.status()==ReservationStatus.ACTIVE
                    ? ErrorCode.RESERVATION_CANCEL_TOO_LATE : ErrorCode.RESERVATION_ALREADY_STARTED);
        }
        return new AiActionView.Target(AiActionView.Seat.from(seat),selection.reservationId(),selection.date(),selection.startTime(),selection.endTime());
    }
    private CreateReservationRequest createRequest(AiActionView.Target target) {
        var req=new CreateReservationRequest(); req.setSeatId(target.seat().id()); req.setDate(target.date());
        req.setStartTime(target.startTime()); req.setEndTime(target.endTime()); return req;
    }
    private User lockUser(UUID owner) {
        var user=users.lockById(owner).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)); em.refresh(user); return user;
    }
    private void requireLogin(User user) {
        var error=AccountPolicy.loginError(user,OffsetDateTime.now(clock)); if(error!=null) throw new BusinessException(error);
    }
    private Stored load(UUID owner, UUID id) {
        var rows=jdbc.query("select * from ai_actions where owner_id=? and action_id=? for update",this::map,owner,id);
        if(rows.isEmpty()) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND); return rows.getFirst();
    }
    private AiActionView projected(Stored stored, UserRole role) {
        var view=stored.view(); if(!view.status().equals("PENDING")) return view;
        String status=null, message=null;
        if(stored.administrator()!=(role==UserRole.ADMIN)) {status="CANCELLED"; message="aiActionService.message";}
        else if(!clock.instant().isBefore(view.expiresAt())) {status="EXPIRED"; message="aiActionService.message7";}
        return status==null ? view : new AiActionView(view.id(),view.conversationId(),view.type(),status,view.target(),view.createdAt(),view.expiresAt(),clock.instant(),null,failure(message));
    }
    private AiActionView normalize(Stored stored, UserRole role) {
        var view=projected(stored,role);
        if(!view.status().equals(stored.view().status())) finish(view.id(),view.status(),null,view.error());
        return view;
    }
    private void finish(UUID id,String status,ReservationResponse result,AiActionView.Failure failure) {
        jdbc.update("update ai_actions set status=?,result=?::jsonb,error=?::jsonb,completed_at=? where action_id=? and status='PENDING'",
                status,result==null?null:json.writeValueAsString(result),failure==null?null:encodeFailure(failure),java.sql.Timestamp.from(clock.instant()),id);
    }
    private Stored map(ResultSet r,int ignored) throws SQLException {
        var view=new AiActionView(r.getObject("action_id",UUID.class),r.getObject("conversation_id",UUID.class),r.getString("action_type"),r.getString("status"),
                json.readValue(r.getString("target"),AiActionView.Target.class),r.getTimestamp("created_at").toInstant(),r.getTimestamp("expires_at").toInstant(),
                r.getTimestamp("completed_at")==null?null:r.getTimestamp("completed_at").toInstant(),r.getString("result")==null?null:json.readValue(r.getString("result"),ReservationResponse.class),
                r.getString("error")==null?null:decodeFailure(r.getString("error")));
        return new Stored(r.getObject("owner_id",UUID.class),r.getBoolean("administrator"),r.getString("target_hash"),view);
    }
    private AiActionView.Failure failure(String key) {
        return new AiActionView.Failure("A0400", Messages.text(key), null, null, key, List.of());
    }
    private record StoredFailure(String code, String message, String reason, Map<String,Object> details, String templateId, List<Object> templateArgs) {}
    private String encodeFailure(AiActionView.Failure f) {
        return json.writeValueAsString(new StoredFailure(f.code(),f.message(),f.reason(),f.details(),f.templateId(),f.templateArgs()));
    }
    private AiActionView.Failure decodeFailure(String value) {
        var f=json.readValue(value,StoredFailure.class); String message=f.message();
        if(f.templateId()!=null && f.templateArgs()!=null && (f.templateId().startsWith("error.") || (f.templateId().startsWith("reservationService.") || f.templateId().startsWith("reservation.")) || f.templateId().startsWith("seatService.") || f.templateId().startsWith("aiActionService."))) {
            try {
                String pattern=Messages.text(f.templateId());
                var placeholders=java.util.regex.Pattern.compile("\\{(\\d+)(?:,[^}]*)?}").matcher(pattern);
                boolean complete=f.templateArgs().stream().noneMatch(java.util.Objects::isNull);
                while(placeholders.find()) if(Integer.parseInt(placeholders.group(1))>=f.templateArgs().size()) complete=false;
                if(complete) message=Messages.text(f.templateId(),f.templateArgs().toArray());
            } catch(RuntimeException invalid) { /* Preserve historical text. */ }
        }
        return new AiActionView.Failure(f.code(),message,f.reason(),f.details(),f.templateId(),f.templateArgs());
    }
    private <T> T run(Supplier<T> work) { return transaction.execute(status -> work.get()); }
    private void requireEnabled(){ if(!properties.isActive()) throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,Messages.message("aiActionService.message8")); }
    private static void require(boolean valid,Messages.Localized message){if(!valid) throw new BusinessException(ErrorCode.PARAM_INVALID,message);}
    private static void requireActive(BooleanSupplier active){if(!active.getAsBoolean()) throw new java.util.concurrent.CancellationException("Generation ended");}
}
