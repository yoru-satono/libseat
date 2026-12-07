package com.libseat.service;

import com.libseat.entity.*;
import com.libseat.repository.WaitlistEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.OffsetDateTime;
import static com.libseat.entity.WaitlistEvent.*;

/** Participates in the caller's transaction and existing locks; never acquires another lock. */
@Service @RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class WaitlistEventService {
    private final WaitlistEventRepository events;
    public void created(Waitlist w,OffsetDateTime at) { save(w,null,Type.CREATED,null,null,null,at); }
    public void notified(Waitlist w,WaitlistStatus before,OffsetDateTime at) { save(w,before,Type.NOTIFIED,null,null,null,at); }
    public void terminate(Waitlist w,Reason reason,Reservation reservation,Source source,OffsetDateTime at) {
        var before=w.getStatus();
        w.setStatus(reason==Reason.CONVERTED?WaitlistStatus.CONVERTED:WaitlistStatus.EXPIRED);
        save(w,before,Type.TERMINATED,reason,reservation,source,at);
    }
    private void save(Waitlist w,WaitlistStatus before,Type type,Reason reason,Reservation r,Source source,OffsetDateTime at) {
        var e=new WaitlistEvent(); e.setWaitlist(w); e.setOccurredAt(at); e.setFromStatus(before); e.setToStatus(w.getStatus());
        e.setEventType(type); e.setTerminalReason(reason); e.setReservation(r); e.setConversionSource(source);
        e.setOfferedStartTime(w.getOfferedStartTime()); e.setOfferedEndTime(w.getOfferedEndTime());
        if(w.getNotifiedAt()!=null) e.setNotificationDeadline(w.getExpiresAt());
        events.save(e);
    }
}
