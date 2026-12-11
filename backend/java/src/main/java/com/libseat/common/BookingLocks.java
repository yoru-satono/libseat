package com.libseat.common;
import com.libseat.persistence.mapper.*;
import com.libseat.persistence.model.*;
import com.libseat.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.UUID;
@Component @RequiredArgsConstructor
public class BookingLocks {
 private final UserMapper users;
 private final SeatMapper seats;
 public record Locked(UserRow user,SeatRow seat) {}
 public Locked acquire(UUID user,UUID seat) {
  var u=users.lockById(user).orElseThrow(()->new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
  var s=seats.lockById(seat).orElseThrow(()->new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
  return new Locked(u,s);
 }
}
