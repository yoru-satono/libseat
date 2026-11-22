with totals as (
 select l.library_id,d.business_date,
{% for f in ['root_reservation_count','checked_root_count','no_show_root_count','active_root_count','cancelled_root_count','usage_seconds','converted_waitlist_count','expired_waitlist_count','pending_waitlist_count'] %}
 coalesce(sum(s.{{f}}),0)::bigint {{f}}{% if not loop.last %},{% endif %}
{% endfor %}
 from {{ ref('dim_library') }} l cross join {{ dates() }} d
 left join {{ ref('dws_library_day') }} s using(library_id,business_date) group by 1,2
)
select *,round(usage_seconds::numeric/60,8)::numeric(30,8) usage_minutes,
 checked_root_count checkin_numerator,checked_root_count+no_show_root_count checkin_denominator,
 no_show_root_count no_show_numerator,checked_root_count+no_show_root_count no_show_denominator,
 converted_waitlist_count waitlist_numerator,converted_waitlist_count+expired_waitlist_count waitlist_denominator,
 round(checked_root_count::numeric/nullif(checked_root_count+no_show_root_count,0),8)::numeric(18,8) checkin_rate,
 round(no_show_root_count::numeric/nullif(checked_root_count+no_show_root_count,0),8)::numeric(18,8) no_show_rate,
 round(converted_waitlist_count::numeric/nullif(converted_waitlist_count+expired_waitlist_count,0),8)::numeric(18,8) waitlist_conversion_rate
from totals
