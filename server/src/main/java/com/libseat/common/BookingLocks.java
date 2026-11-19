package com.libseat.common;
import com.libseat.repository.*;
import com.libseat.entity.*;
import jakarta.persistence.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.UUID;
@Component @RequiredArgsConstructor
public class BookingLocks {
    private final UserRepository users;
    private final SeatRepository seats;
    @PersistenceContext private EntityManager em;
    public void acquire(UUID user, UUID seat) {
        var u = users.lockById(user).orElseThrow(() -> new com.libseat.exception.BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        em.refresh(u);
        var s = seats.lockById(seat).orElseThrow(() -> new com.libseat.exception.BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        em.refresh(s);
    }
    public void refresh(Object entity) { em.refresh(entity, LockModeType.PESSIMISTIC_WRITE); }
}
