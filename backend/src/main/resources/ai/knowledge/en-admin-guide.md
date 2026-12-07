# LibSeat administrator guide

Available to administrators. This guide describes the management pages and fixed application behavior.

## manage-libraries | Maintain libraries and seats
A library name must be unique across the system. Seat numbers are unique within a library. Seats support floors, areas, power, computers, windows, and coordinates. Floor zero and negative floors are valid. Disable a seat with reservation or waitlist history instead of deleting it. A library with seats or rules cannot be deleted. Seat QR tokens are available only through the protected administration endpoint.

## manage-rules | Configure global and library rules
A library override replaces the entire global rule set and requires all ten settings. Opening time must precede closing time. The minimum reservation cannot exceed the single reservation maximum, which cannot exceed the daily limit. Removing an override restores the global rules. Changes apply to future actions and scheduled processing. The system does not attach rule snapshots to reservations. Query effective rules for current settings.

## manage-users | Restore account access
Setting an account to ACTIVE clears its lock expiry, suspension expiry, and failed login count. Explicit LOCKED or SUSPENDED status does not automatically become ACTIVE. Suspended users can access existing reservations but cannot create or extend them, or join or confirm waitlists. Apply account changes through the administration page. Chat cannot carry them out.

## review-profile | Review profile change requests
Requests for student or staff ID, legal name, or department can be approved or rejected once. The service locks the user during submission, and a partial unique index prevents two pending requests for one field. Different fields can be pending concurrently. The old value is read after locking and may be null for a department. Approval still checks field validation and uniqueness.

## admin-cancel | Cancel an active reservation as an administrator
The administration screen can cancel an ACTIVE reservation inside the normal 30-minute cutoff. Cancellation stores a reason, notifies the user, records an audit event, and tries to advance the waitlist in the transaction. Checked-in and completed bookings cannot use this flow. The personal assistant only handles the signed-in administrator's own reservations under ordinary user rules, including the 30-minute cutoff.

## audit-notifications | Notifications and audit records
Reservation creation, cancellation, extension, no-show processing, and waitlist offers can send notifications. Administrative account and rule changes and profile reviews record audit events. A waitlist message does not hold a seat. Use the existing management pages for actual audit records and account data. The knowledge base explains mechanisms and contains no private records or messages.

## admin-analytics | Analytics access and freshness
The Analytics page and /admin/ai are restricted to administrators. Server startup configuration selects one source for all entries. In online mode, tools read committed business records and show the calculation cutoff, query time and calendar-period status. In offline mode, tools read published warehouse results and show publication dates, missing dates and batches. Neither mode automatically falls back to another source. Online COMPLETE means the calendar period ended, not that all business states settled. Periods containing today cannot produce comparison differences or ranking. Retry BUSY manually; it does not mean zero. Missing offline publication limits results to available summaries and missing dates, without differences or ranking.

The operations assistant queries eight live metrics (five offline), compares equal-length periods in one snapshot, and ranks libraries. It cannot run arbitrary SQL or return personal details. Obtain actual values with tools. Online historical queries use current business records, library names and seat attributes, and cannot reconstruct arbitrary past states. Saved reports keep their original facts; older reports remain readable and exportable as PDF. Losing administrator access prevents reading or continuing operations conversations.

Live metric version 2.0 adds distinct checked-in users, recorded minutes per checked-in user and root cancellation rate. User counts cannot be added across dates or libraries. Read-only getWaitlistProcess discloses coverage, reasons, notified conversion including regular booking matches, pending outcomes and waiting times. Legacy rows without creation events have unknown processes. weekly-online-v1 reports retain five metrics at version 1.0.

Online queryTrends returns deterministic daily facts for eight metrics, excluding today and retaining tied and small samples. Multiple results keep separate scopes and cutoffs; never sum overlaps or infer causes. New weekly-online-v2 reports use weekly-select-v2 with eight metrics, two weeks of trends and waitlist processes. Historical weekly-v1 and weekly-online-v1 snapshots and PDFs remain readable. The model only selects this report’s fact IDs and suggestions allowed by coverage and sample size.
