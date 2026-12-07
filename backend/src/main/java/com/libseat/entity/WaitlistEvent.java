package com.libseat.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.*;
import java.util.UUID;

@Entity
@Table(name="waitlist_events")
@Getter @Setter @NoArgsConstructor
public class WaitlistEvent {
    public enum Type { CREATED, NOTIFIED, TERMINATED }
    public enum Reason { CANCELLED, WAIT_EXPIRED, OFFER_EXPIRED, INELIGIBLE, CONVERTED }
    public enum Source { WAITLIST_CONFIRM, RESERVATION_MATCH }
    @Id @GeneratedValue(strategy=GenerationType.UUID) @Column(name="event_id") private UUID id;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="waitlist_id") private Waitlist waitlist;
    @Column(name="occurred_at",nullable=false) private OffsetDateTime occurredAt;
    @Enumerated(EnumType.STRING) @Column(name="from_status") private WaitlistStatus fromStatus;
    @Enumerated(EnumType.STRING) @Column(name="to_status",nullable=false) private WaitlistStatus toStatus;
    @Enumerated(EnumType.STRING) @Column(name="event_type",nullable=false) private Type eventType;
    @Enumerated(EnumType.STRING) @Column(name="terminal_reason") private Reason terminalReason;
    @Column(name="offered_start_time") private LocalTime offeredStartTime;
    @Column(name="offered_end_time") private LocalTime offeredEndTime;
    @Column(name="notification_deadline") private OffsetDateTime notificationDeadline;
    @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="reservation_id") private Reservation reservation;
    @Enumerated(EnumType.STRING) @Column(name="conversion_source") private Source conversionSource;
}
