with groups as (select distinct library_id,floor,area from {{ ref('dim_seat') }}),
 sessions as (
 select library_id,business_date,floor,area,count(*)::bigint root_reservation_count,
 count(*) filter(where is_checked)::bigint checked_root_count,
 count(*) filter(where root_status='NO_SHOW')::bigint no_show_root_count,
 count(*) filter(where root_status='ACTIVE')::bigint active_root_count,
 count(*) filter(where root_status='CANCELLED')::bigint cancelled_root_count,
 sum(usage_seconds)::bigint usage_seconds
 from {{ ref('dwd_usage_session') }} group by 1,2,3,4
), waits as (
 select library_id,business_date,floor,area,count(*) filter(where converted)::bigint converted_waitlist_count,
 count(*) filter(where expired)::bigint expired_waitlist_count,count(*) filter(where pending)::bigint pending_waitlist_count
 from {{ ref('dwd_waitlist') }} group by 1,2,3,4
)
select g.library_id,d.business_date,g.floor,g.area,
{% for f in ['root_reservation_count','checked_root_count','no_show_root_count','active_root_count','cancelled_root_count','usage_seconds'] %}
 coalesce(s.{{f}},0)::bigint {{f}},
{% endfor %}
 coalesce(w.converted_waitlist_count,0)::bigint converted_waitlist_count,
 coalesce(w.expired_waitlist_count,0)::bigint expired_waitlist_count,
 coalesce(w.pending_waitlist_count,0)::bigint pending_waitlist_count
from groups g cross join {{ dates() }} d
left join sessions s using(library_id,business_date,floor,area)
left join waits w using(library_id,business_date,floor,area)
