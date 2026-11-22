{% set tables = {
 'libraries': ('library_id',['library_id','name']),
 'seats': ('seat_id',['seat_id','library_id','seat_no','floor','area','status','has_computer','has_power','has_window']),
 'users': ('user_id',['user_id','role','status']),
 'reservations': ('reservation_id',['reservation_id','user_id','seat_id','date','start_time','end_time','status']),
 'waitlists': ('waitlist_id',['waitlist_id','user_id','seat_id','date','start_time','end_time','status']),
 'system_rules': ('rule_id',['rule_id','open_time_start','open_time_end','advance_days_max','single_min_minutes','single_max_hours','daily_max_hours','checkin_early_minutes','checkin_late_minutes','no_show_threshold','suspend_days']) } %}
{% for name, spec in tables.items() %}
{% if not loop.first %} union all {% endif %}
select 'DUPLICATE_PRIMARY_KEY'::text code,'ERROR'::text severity,'{{ name }}'::text entity,
 coalesce({{ spec[0] }}::text,'NULL') record_id,null::date business_date,'duplicate source key'::text details
from {{ input_table(name) }} group by {{ spec[0] }} having count(*)>1
union all
select 'MISSING_REQUIRED','ERROR','{{ name }}',coalesce({{ spec[0] }}::text,'NULL'),null::date,'required field is null'
from {{ input_table(name) }} where {% for field in spec[1] %}{{ field }} is null {% if not loop.last %}or {% endif %}{% endfor %}
{% endfor %}
{% for name, pk in [('reservations','reservation_id'),('waitlists','waitlist_id')] %}
union all
select 'MISSING_REFERENCE','ERROR','{{ name }}',r.{{ pk }}::text,r.date,'missing user or seat'
from {{ input_table(name) }} r
left join {{ input_table('users') }} u using(user_id)
left join {{ input_table('seats') }} s using(seat_id)
where u.user_id is null or s.seat_id is null
union all
select 'INVALID_INTERVAL','ERROR','{{ name }}',{{ pk }}::text,date,'start must precede end'
from {{ input_table(name) }} where start_time>=end_time
{% endfor %}
union all
select 'MISSING_LIBRARY','ERROR','seats',s.seat_id::text,null::date,'missing library'
from {{ input_table('seats') }} s left join {{ input_table('libraries') }} l using(library_id) where l.library_id is null
union all
select 'MISSING_PARENT','ERROR','reservations',r.reservation_id::text,r.date,'missing parent'
from {{ input_table('reservations') }} r left join {{ input_table('reservations') }} p on r.parent_id=p.reservation_id
where r.parent_id is not null and p.reservation_id is null
union all
select 'CHAIN_IDENTITY_MISMATCH','ERROR','reservations',r.reservation_id::text,r.date,'parent identity/date differs'
from {{ input_table('reservations') }} r join {{ input_table('reservations') }} p on r.parent_id=p.reservation_id
where row(r.user_id,r.seat_id,r.date) is distinct from row(p.user_id,p.seat_id,p.date)
union all
select 'MISSING_CHECKIN','ERROR','reservations',reservation_id::text,date,'checked state needs checkin_at'
from {{ input_table('reservations') }} where status in ('CHECKED_IN','IN_USE','COMPLETED') and checkin_at is null
union all
select 'MISSING_COMPLETION','ERROR','reservations',reservation_id::text,date,'completed state needs completed_at'
from {{ input_table('reservations') }} where status='COMPLETED' and completed_at is null
union all
select 'REVERSED_ACTIONS','ERROR','reservations',reservation_id::text,date,'completion precedes checkin'
from {{ input_table('reservations') }} where completed_at<checkin_at
union all
select 'INVALID_STATUS','ERROR','reservations',reservation_id::text,date,'unknown reservation status'
from {{ input_table('reservations') }} where status not in ('ACTIVE','CHECKED_IN','IN_USE','COMPLETED','CANCELLED','NO_SHOW')
union all
select 'INVALID_STATUS','ERROR','waitlists',waitlist_id::text,date,'unknown waitlist status'
from {{ input_table('waitlists') }} where status not in ('WAITING','NOTIFIED','CONVERTED','EXPIRED')
union all
select 'INVALID_DIMENSION','ERROR','seats',seat_id::text,null::date,'unknown area/status'
from {{ input_table('seats') }} where area not in ('QUIET','DISCUSSION','COMPUTER') or status not in ('AVAILABLE','UNAVAILABLE')
union all
select 'INVALID_DIMENSION','ERROR','users',user_id::text,null::date,'unknown role/status'
from {{ input_table('users') }} where role not in ('STUDENT','TEACHER','ADMIN') or status not in ('INACTIVE','ACTIVE','LOCKED','SUSPENDED')
union all
select 'DUPLICATE_RULE_SCOPE','ERROR','system_rules',coalesce(library_id::text,'GLOBAL'),null::date,'multiple rules for scope'
from {{ input_table('system_rules') }} group by library_id having count(*)>1
union all
select 'MISSING_REFERENCE','ERROR','system_rules',r.rule_id::text,null::date,'rule library missing'
from {{ input_table('system_rules') }} r left join {{ input_table('libraries') }} l using(library_id)
where r.library_id is not null and l.library_id is null
union all
select 'MISSING_EFFECTIVE_RULE','ERROR','libraries',l.library_id::text,null::date,'no library/global rule'
from {{ input_table('libraries') }} l where not exists(select 1 from {{ input_table('system_rules') }} r where r.library_id=l.library_id or r.library_id is null)
