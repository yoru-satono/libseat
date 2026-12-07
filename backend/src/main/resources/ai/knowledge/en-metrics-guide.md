# LibSeat operations metric definitions

Available to administrators. Definitions follow the v1.0 metric contract.

## metric-conventions | Business dates and root reservations
Live and offline modes share metric formulas. Live results have a single cutoff; COMPLETE means the calendar period ended, not that all business statuses settled. Offline mode retains publication dates and batches.

Business time uses Asia/Shanghai and intervals include start and exclude end. Extensions join their root reservation through parent_id and do not count as separate reservations. as_of is the snapshot cutoff. Do not add snapshots at different cutoffs. Recorded usage and physical occupancy are distinct. Date filters include both ends. The default is the last seven full calendar days; last week is the previous Monday through Sunday. Comparisons need equal-length periods. Online comparisons require complete calendar days; periods containing today are IN_PROGRESS and have no differences or ranking. A successful online query without business records is EMPTY, with zero counts and null rates for zero denominators. Offline comparisons require complete publication: no published facts count as zero, while unpublished data are missing. Unavailability, timeout, BUSY and severe quality errors are failures, never empty results. Aggregate rates by total numerator over total denominator. Use percentage points for rate differences and divide by the prior value for relative change. A zero baseline prevents relative change and a zero denominator leaves the rate undefined.

## reservation-count | Root reservation count
root_reservation_count counts each root by business date and the seat's library. Extension segments do not add reservations. Usage is calculated from segment intervals within the root chain. Show business dates, the online cutoff and query time, or the offline publication evidence, alongside the count.

## checkin-rate | Check-in rate
C is the number of roots with a check-in timestamp and status CHECKED_IN, IN_USE, or COMPLETED. N is the number of NO_SHOW roots. The check-in rate is C/(C+N). ACTIVE and CANCELLED are excluded. A determined check-in outcome does not mean that the reservation has ended. Analytics reads saved states and does not infer no-shows from the clock. If C+N is zero, the rate is undefined.

## no-show-rate | No-show rate
The no-show rate is N/(C+N), where N counts NO_SHOW roots and C is the check-in numerator. It adds to the check-in rate before rounding when the denominator is nonzero. ACTIVE and CANCELLED are excluded. The user's cumulative no_show_count resets after reaching a threshold and cannot replace the root count.

## usage-minutes | Recorded usage minutes
Use CHECKED_IN, IN_USE, and COMPLETED segments. Use the later of booked start and check-in, and the earliest of booked end, completion if present, and as_of. Empty intervals count zero. Take the union within each root chain, sum whole seconds, and divide by 60. Early check-in adds no extra duration; late arrival and early checkout shorten usage. A future pre-checked-in extension adds zero. This does not deduplicate one user across seats or measure physical occupancy. Missing check-in or completion times on completed records are data quality issues.

## waitlist-conversion | Waitlist conversion rate
V counts CONVERTED entries and E counts EXPIRED entries. The rate is V/(V+E), using the waitlist target date and seat's library. WAITING and NOTIFIED are tracked as unresolved and excluded. Regular bookings can convert matching waitlists. Cancellations and natural expiration are both EXPIRED. This rate is not a notification click-through rate. It is undefined when V+E is zero.
