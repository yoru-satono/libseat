package com.libseat.common;
import com.libseat.entity.*;
import java.time.*;

/** Pure projection rules shared by detail responses and batched read models. */
public final class ReservationCapabilities {
    public static final int CANCEL_BEFORE_MINUTES=30;
    public static final int RENEW_BEFORE_MINUTES=15;
    private ReservationCapabilities() {}
    public static boolean occupying(ReservationStatus status) {return status==ReservationStatus.ACTIVE || checked(status);}
    public static boolean checked(ReservationStatus status) {return status==ReservationStatus.CHECKED_IN || status==ReservationStatus.IN_USE;}
    public static boolean cancel(ReservationStatus status,LocalDateTime start,LocalDateTime now) {return status==ReservationStatus.ACTIVE && !now.isAfter(start.minusMinutes(CANCEL_BEFORE_MINUTES));}
    public static boolean checkin(ReservationStatus status,LocalDateTime start,LocalDateTime end,int early,int late,LocalDateTime now) {return status==ReservationStatus.ACTIVE && !now.isBefore(start.minusMinutes(early)) && !now.isAfter(start.plusMinutes(late)) && now.isBefore(end);}
    public static boolean renew(ReservationStatus status,SeatStatus seat,boolean eligible,LocalDateTime end,boolean child,LocalDateTime now) {return seat==SeatStatus.AVAILABLE && eligible && checked(status) && !now.isBefore(end.minusMinutes(RENEW_BEFORE_MINUTES)) && now.isBefore(end) && !child;}
    public static boolean checkout(ReservationStatus status,boolean parent,LocalDateTime start,boolean activeChild,LocalDateTime now) {return checked(status) && !(parent && now.isBefore(start)) && !activeChild;}
}
