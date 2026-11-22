-- depends_on: {{ ref('quality_chain') }}
select r.reservation_id,r.parent_id,c.root_id,r.user_id,r.seat_id,s.library_id,r.date business_date,
 r.start_time,r.end_time,r.status,r.checkin_at,r.completed_at,s.floor,s.area,u.department,
 case when r.status in ('CHECKED_IN','IN_USE','COMPLETED') then
 greatest((r.date+r.start_time) at time zone 'Asia/Shanghai',r.checkin_at) end effective_start,
 case when r.status in ('CHECKED_IN','IN_USE','COMPLETED') then
 least((r.date+r.end_time) at time zone 'Asia/Shanghai',r.completed_at,{{ cutoff() }}) end effective_end,
 r.parent_id is null is_root,
 (r.status in ('CHECKED_IN','IN_USE','COMPLETED') and r.checkin_at is not null) is_checked
from {{ input_table('reservations') }} r join {{ ref('chain_map') }} c using(reservation_id)
join {{ ref('dim_seat') }} s using(seat_id) join {{ ref('dim_user') }} u using(user_id)
join {{ dates() }} d on r.date=d.business_date
