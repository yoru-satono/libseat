-- Compatibility probe only: these are input counts, not the five M2 metrics.
with reservation_counts as (
    select case_id,
           count(*)::bigint as reservation_segment_count,
           count(*) filter (where parent_id is null)::bigint as root_reservation_count
    from {{ source('m0', 'fixture_reservations') }}
    group by case_id
), waitlist_counts as (
    select case_id, count(*)::bigint as waitlist_count
    from {{ source('m0', 'fixture_waitlists') }}
    group by case_id
)
select c.case_id,
       coalesce(r.reservation_segment_count, 0)::bigint as reservation_segment_count,
       coalesce(r.root_reservation_count, 0)::bigint as root_reservation_count,
       coalesce(w.waitlist_count, 0)::bigint as waitlist_count
from {{ source('m0', 'fixture_cases') }} c
left join reservation_counts r using (case_id)
left join waitlist_counts w using (case_id)
