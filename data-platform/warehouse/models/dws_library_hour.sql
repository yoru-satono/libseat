with pieces as (
 select u.root_id,u.library_id,u.business_date,u.floor,u.area,h.hour,
 coalesce(sum(greatest(extract(epoch from (least(upper(x),h.start_at+interval '1 hour')-
 greatest(lower(x),h.start_at))),0)*1000000),0)::bigint micros
 from {{ ref('dwd_usage_session') }} u
 cross join lateral (select n as "hour",(u.business_date+make_time(n,0,0)) at time zone 'Asia/Shanghai' start_at from generate_series(0,23) n) h
 join lateral unnest(u.usage_ranges) x on lower(x)<h.start_at+interval '1 hour' and upper(x)>h.start_at
 group by 1,2,3,4,5,6
), cumulative as (
 select *,sum(micros) over(partition by root_id order by hour rows unbounded preceding) cumulative_micros from pieces
), apportioned as (
 select *, (floor(cumulative_micros/1000000)-floor((cumulative_micros-micros)/1000000))::bigint seconds from cumulative
), hourly as (
 select library_id,business_date,floor,area,hour,sum(seconds)::bigint usage_seconds from apportioned group by 1,2,3,4,5
), groups as (select distinct library_id,floor,area from {{ ref('dim_seat') }})
select g.library_id,d.business_date,g.floor,g.area,n.hour,coalesce(h.usage_seconds,0)::bigint usage_seconds
from groups g cross join {{ dates() }} d cross join generate_series(0,23) n(hour)
left join hourly h using(library_id,business_date,floor,area,hour)
