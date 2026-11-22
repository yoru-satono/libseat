-- depends_on: {{ ref('quality_chain') }}
select w.waitlist_id,w.user_id,w.seat_id,s.library_id,w.date business_date,s.floor,s.area,w.status,
 w.status='CONVERTED' converted,w.status='EXPIRED' expired,w.status in ('WAITING','NOTIFIED') pending
from {{ input_table('waitlists') }} w join {{ ref('dim_seat') }} s using(seat_id)
join {{ dates() }} d on w.date=d.business_date
