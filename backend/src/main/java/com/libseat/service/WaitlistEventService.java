package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.persistence.WriteSupport;

import com.libseat.entity.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.OffsetDateTime;


/** Participates in the caller's transaction and existing locks; never acquires another lock. */
@Service @RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class WaitlistEventService {
    private final WaitlistEventMapper events;
    private final WaitlistMapper waitlists;
    public void created(WaitlistRow w,OffsetDateTime at) { save(w,null,WaitlistEventType.CREATED,null,null,null,at); }
    public void notified(WaitlistRow w,WaitlistStatus before,OffsetDateTime at) { save(w,before,WaitlistEventType.NOTIFIED,null,null,null,at); }
    public void terminate(WaitlistRow w,WaitlistTerminalReason reason,ReservationRow reservation,WaitlistConversionSource source,OffsetDateTime at) {
        var before=w.getStatus();
        w.setStatus(reason==WaitlistTerminalReason.CONVERTED?WaitlistStatus.CONVERTED:WaitlistStatus.EXPIRED);
        WriteSupport.update(waitlists,"waitlist_id",w.getId(),"status",w.getStatus());
        save(w,before,WaitlistEventType.TERMINATED,reason,reservation,source,at);
    }
    private void save(WaitlistRow w,WaitlistStatus before,WaitlistEventType type,WaitlistTerminalReason reason,ReservationRow r,WaitlistConversionSource source,OffsetDateTime at) {
        var e=new WaitlistEventRow(); e.setWaitlistId(w.getId()); e.setOccurredAt(at); e.setFromStatus(before); e.setToStatus(w.getStatus());
        e.setEventType(type); e.setTerminalReason(reason); e.setReservationId(r==null?null:r.getId()); e.setConversionSource(source);
        e.setOfferedStartTime(w.getOfferedStartTime()); e.setOfferedEndTime(w.getOfferedEndTime());
        if(w.getNotifiedAt()!=null) e.setNotificationDeadline(w.getExpiresAt());
        events.insert(e);
    }
}
