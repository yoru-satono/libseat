# LibSeat operations metric definitions

Available to administrators. Live metrics use version 2.0 (2026-12-07), with contract online-v1. Offline analytics and weekly-online-v1 reports retain the original five v1.0 metrics.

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

## metric-attendance | Checked-in users and recorded minutes per user
checkedInUserCount (CHECKED_IN_USERS) counts distinct users of roots meeting the existing check-in status and timestamp definition. Each day, whole period, daily library and whole-period library scope is independently deduplicated. Never add counts across days or libraries. User IDs remain inside database aggregation.
usageMinutesPerCheckedInUser (USAGE_MINUTES_PER_CHECKED_IN_USER) = recorded usage seconds / 60 / distinct checked-in users in the same scope; zero users returns null. This is recorded usage per user, not physical attendance or occupancy. User and minute changes are numeric; a zero baseline has no relative change.

## metric-cancellation | Root cancellation rate
rootCancellationRate (ROOT_CANCELLATION_RATE) = cancelled roots / all roots, with rootCancellationNumerator and rootCancellationDenominator. Cancelled renewal children do not add cancellations. All roots include active and no-show records. A zero denominator is null. Changes use percentage points and small samples remain labelled.

## metric-waitlist-process | Waitlist process and coverage
Online-only getWaitlistProcess uses waitlist target business dates and current library, floor and area dimensions. Collection start persists across migration reruns. Older waitlists without a creation event are incomplete; historical reasons remain unknown. Creation, each actual notification and termination commit with business state, bookings and station notifications in one transaction.
Reasons are CANCELLED, WAIT_EXPIRED, OFFER_EXPIRED, INELIGIBLE and CONVERTED. Distribution includes only complete, terminated processes. Conversion after notification uses complete, notified and terminated waitlists as the denominator; successful conversions form the numerator. Repeated notifications count once. Both WAITLIST_CONFIRM and regular booking RESERVATION_MATCH conversions are included and disclosed separately. Complete notified waitlists with pending outcomes are separate and excluded from the denominator.
Average minutes from creation to termination and from creation to conversion each disclose sample size; no samples returns null. Mark insufficient coverage for uncollected historical ranges and incomplete processes. Unknown history is not zero. The original waitlist conversion metric V/(V+E) is unchanged. Saved reports and PDFs retain their metric and template versions.


## metric-trends | Daily trend facts and report versions
queryTrends is online and administrator only. It uses date, library, floor and area filters, defaults to the preceding seven complete calendar days and supports eight metrics. The server calculates tied maxima/minima, largest adjacent-day rises/falls and longest strict rising/falling runs. Runs require at least three consecutive days; flat, null and missing dates break them. Today is excluded with its date disclosed. No business records produce no meaningful trend; zero denominators remain null. Rate changes use percentage points, counts and minutes use numeric differences, zero baselines have null relative changes and small samples remain flagged. Never add daily distinct user counts.
The model receives compact facts, with the first ten entries and total/truncation flags for long tied collections. Cards and history retain full daily and tied evidence. Multiple results in one turn are described separately by scope, metric, asOf and result ID; overlapping periods are never summed and causes are never inferred. Retry BUSY manually. COMPLETE only means the calendar period ended.
weekly-online-v2 / weekly-select-v2 saves eight metrics at version 2.0, two weeks of trend facts, two waitlist process sections and four charts. All evidence shares one read snapshot and cutoff; the transaction ends before model calls. The model only selects this report's fact IDs and allowed investigation suggestions, up to three summaries, changes and suggestions each. Unknown, duplicate, cross-report IDs and free numeric prose cannot become READY. Small samples and insufficient coverage limit suggestions. weekly-v1 and weekly-online-v1 keep their saved facts and historical PDFs without recalculation.
