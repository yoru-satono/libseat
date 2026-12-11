# LibSeat user guide and rules

This guide describes the website and stable reservation rules. Query the current effective rules for each library's settings.

## booking-time | Reservation dates and time slots
LibSeat uses Asia/Shanghai for business time. A reservation cannot cross midnight. Start and end times must be on whole minutes, start must precede end, and start cannot be in the past. Slots include the start and exclude the end, so one reservation can end at 14:00 and another begin at 14:00. Search two dates separately for a slot that crosses midnight. Each part must satisfy the library's hours, advance booking window, and duration rules.

## find-seats | Find seats by location and facilities
On Find Seats, select a library, date, start time, and end time. Filter by floor, area, power, computer, or window seat. Floor zero and negative floors are valid filters. The assistant also needs an exact date and time slot. It can search across libraries and asks you to choose if several library names match. Availability means there was no conflict when queried. Only submission checks all booking conditions, and a search does not reserve the seat.

## effective-rules | Library rules and global defaults
A seat uses the full rule set for its library. If the library has no override, all global rules apply. The system does not combine fields from the two rule sets. A null libraryId in the effective rules indicates the global defaults. Settings cover opening hours, advance booking, duration, daily quota, check-in windows, no-show thresholds, and suspension length. Query the target library for current values; seed data are just examples.

## create-booking | Submit a reservation
Sign in, choose a seat and complete time slot, then submit the reservation form. Your account and seat must be eligible. The slot must satisfy advance booking, opening hours, duration, daily quota, and conflict checks. A search does not hold a seat, and someone else may book it first. The assistant can prepare a confirmation card from an actual search result. The server books only when you click Confirm Reservation and the request succeeds. A proposal expires after five minutes and does not hold the seat. Search again if you change the target or time.

## daily-quota | Daily booking quota
The daily limit covers one user and business date across all libraries. The target library's limit applies. ACTIVE, CHECKED_IN, and IN_USE reservations count for their full booked duration. CANCELLED and NO_SHOW count as zero. COMPLETED counts up to the earlier of the booked end and actual completion, with a minimum of zero. Early checkout returns unused quota, and an extension adds its duration. Query current library rules for the limit.

## booking-conflict | Conflicts and occupancy
ACTIVE, CHECKED_IN, and IN_USE block overlapping reservations for the same seat and date. COMPLETED, CANCELLED, and NO_SHOW do not. Normal check-in changes status to CHECKED_IN; IN_USE remains for compatibility. Adjacent slots do not conflict. The current system does not guarantee that a user cannot book different seats for overlapping times.

## my-bookings | View reservations and available actions
My Reservations supports status and date filters. The details show seat, library, time, and status. The server recalculates whether you can cancel, check in, extend, or check out. Buttons and assistant cards show the state when queried. Conditions can change before you act. The assistant can look up and prepare confirmation cards for your own reservations only. Administrators using personal chat are also limited to their own reservations.

## cancel-booking | How and when to cancel a reservation
You can cancel only an ACTIVE reservation. Open its details and choose Cancel, or click Confirm Cancellation on the assistant's card. You can cancel exactly 30 minutes before the start, but not later. A late attempt returns B0301. A reservation outside ACTIVE returns B0300. Successful cancellation releases the seat and may notify someone on the waitlist. Check the current canCancel field for a particular reservation. Closing a proposal does not cancel the booking. If a completed card is already visible, you can still click it after chat stops. If the response is lost, reopen the existing operation to check its status.

## check-in | QR code and check-in window
Use the reservation details to check in with the matching seat QR code. The reservation must be your own and ACTIVE. Both ends of the configured early arrival and late grace window are inclusive, but you must check in before the reservation ends. Query the library's current rules for the window. Duplicate attempts fail. An invalid time returns B0400, and an invalid QR code returns A0400. Do not send QR tokens to the assistant.

## no-show | Missing check-in
A scheduled task marks an ACTIVE reservation NO_SHOW if it has not been checked in by the late grace deadline or reservation end. This increments the user's no-show count. When the library threshold is reached, booking privileges are suspended for the configured duration and the cumulative count resets. Query the library for the current threshold and duration. The task can run after the boundary, so check the saved status.

## check-out | Check out early
Use the details page for your CHECKED_IN or IN_USE reservation. Checkout records completion, sets COMPLETED, releases the unused slot, and returns unused quota. Repeated checkout of a completed reservation returns that same record. You cannot check out a reservation that was never checked in or separately check out a future extension. If an extension is active, use its details. Checkout cancels unused future extensions and completes the active part.

## renew-booking | Extend a reservation
You can extend a checked-in reservation in the last 15 minutes before its current end. The seat and account must be eligible and there must be no direct extension that still occupies the seat. The new end must be later and meet opening hours, minimum duration, and daily quota. The total continuous chain must fit the single reservation maximum. Success creates a new checked-in child segment without changing the original end time or requiring another check-in. Conflicts return B0500. An invalid state or window returns B0501.

## join-waitlist | Join the waitlist
Choose a seat, date, and complete time slot from the waitlist or seat screen. Joining checks account, seat, and time rules, but does not reserve quota. The slot does not have to be full. A matching seat, date, and exact times already in WAITING or NOTIFIED returns B0600. WAITING expires at the requested end minus the library minimum reservation duration. The assistant can only look up waitlist entries.

## waitlist-notice | Waitlist offers and seat availability
Cancellation, administrative cancellation, a no-show, or early checkout may release a slot. The system checks WAITING entries by creation time and then ID, skips ineligible accounts, and considers the actual free interval. It notifies one person and sets NOTIFIED. An offer does not hold the seat or guarantee a booking. While a valid offer overlaps the released interval, the next person is not notified.

## confirm-waitlist | Confirm a waitlist offer
Use the Waitlist page to confirm a NOTIFIED entry for the offeredStartTime and offeredEndTime. Confirm before expiresAt, the earlier of five minutes after notification and the offered end minus the library minimum duration. If the offered start has passed, the server moves it to the next whole minute and applies all regular reservation checks. A successful booking changes the entry to CONVERTED. A failed booking leaves the prior status in place.

## cancel-waitlist | Cancel a waitlist entry
WAITING means waiting, NOTIFIED means offered, CONVERTED means booked, and EXPIRED means no longer active. Cancelling a WAITING or NOTIFIED entry sets EXPIRED. Cancelling a NOTIFIED entry immediately tries the next eligible person. Cancelling a WAITING entry does not send another notification. Natural expiry also sets EXPIRED. A regular booking can convert your matching waitlist entry for the same seat if the entry covers the whole booking.

## account-access | Locked, inactive, and suspended accounts
INACTIVE and locked accounts cannot sign in or use authenticated endpoints. A suspended account can sign in, view reservations, and use otherwise allowed cancellation, check-in, and checkout. It cannot create or extend reservations, or join or confirm a waitlist. Explicit LOCKED and SUSPENDED states require administrator action and do not become ACTIVE just because the deadline passed. The assistant cannot change account status.

## account-profile | Registration, activation, and profile updates
Activate a new account using the email link. Passwords must contain letters and digits and be 8 to 100 characters. You can update your phone directly. Changing a password requires the old password. Changes to student or staff ID, name, or department require approval. You can have one pending request per field and can submit again after a decision. Never send passwords or verification tokens to the assistant.

## account-email | Change your email or reset a password
Your old address remains active until you confirm the new address. A new change request invalidates unused email change tokens. The reset request reports success whether or not the address is registered. Resetting a password does not remove locks or suspensions. Complete these actions on the website using the email link, and never send the token or password to the assistant.
