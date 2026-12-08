-- All source values are parameters. Only aggregated facts and quality counts leave SQL.
with recursive
seats_filtered as (
 select seat_id from seats where (:library::uuid is null or library_id=:library::uuid)
 and (:floor::integer is null or floor=:floor::integer) and (:area::text is null or area::text=:area)
), seed as materialized (
 select reservation_id from reservations r
 where ((r.date between :from::date and :to::date) or (r.date between :previousFrom::date and :previousTo::date))
 and (r.seat_id in (select seat_id from seats_filtered) or
      (:library::uuid is null and :floor::integer is null and :area::text is null))
), boundaries(id) as (
 select r.parent_id from reservations r join seed s using(reservation_id)
 left join seed p on p.reservation_id=r.parent_id where r.parent_id is not null and p.reservation_id is null
 union
 select c.reservation_id from reservations c join seed p on p.reservation_id=c.parent_id
 left join seed s on s.reservation_id=c.reservation_id where s.reservation_id is null
), external(id) as (
 select r.reservation_id from reservations r join boundaries b on b.id=r.reservation_id
 union
 select related.reservation_id from external e join reservations current on current.reservation_id=e.id
 cross join lateral (select r.reservation_id from reservations r
  where (r.reservation_id=current.parent_id or r.parent_id=current.reservation_id)
  and not exists(select 1 from seed s where s.reservation_id=r.reservation_id)) related
), connected(id,selected) as (
 select reservation_id,true from seed union all select id,false from external
), src as materialized (
 select r.reservation_id,r.parent_id,r.user_id,r.seat_id,r.date,r.start_time,r.end_time,r.status,
 r.checkin_at,r.completed_at,c.selected,s.library_id,s.floor,s.area,u.user_id is not null valid_user,l.library_id is not null valid_library
 from reservations r join connected c on c.id=r.reservation_id
 left join seats s on s.seat_id=r.seat_id left join users u on u.user_id=r.user_id
 left join libraries l on l.library_id=s.library_id
), walk(origin,node,parent_id,path,cycle) as (
 select c.reservation_id,c.reservation_id,c.parent_id,array[c.reservation_id],false
 from src c left join src p on p.reservation_id=c.parent_id
 where c.parent_id is not null and (p.reservation_id is null or p.parent_id is not null)
 union all
 select w.origin,p.reservation_id,p.parent_id,w.path||p.reservation_id,p.reservation_id=any(w.path)
 from walk w join src p on p.reservation_id=w.parent_id where not w.cycle
), chains as (
 select reservation_id,reservation_id root_id,false cycle from src where parent_id is null
 union all
 -- Direct children already identify their root; recursive paths are only needed for deeper/invalid chains.
 select c.reservation_id,p.reservation_id root_id,false cycle from src c join src p on p.reservation_id=c.parent_id where p.parent_id is null
 union all
 select origin reservation_id,(max(node::text) filter(where parent_id is null))::uuid root_id,
 bool_or(cycle) cycle from walk group by origin
), waits as materialized (
 select w.waitlist_id,w.user_id,w.seat_id,w.date,w.start_time,w.end_time,w.status,s.library_id,s.floor,s.area,
 u.user_id is not null valid_user,l.library_id is not null valid_library
 from waitlists w left join seats s on s.seat_id=w.seat_id left join users u on u.user_id=w.user_id
 left join libraries l on l.library_id=s.library_id
 where ((w.date between :from::date and :to::date) or (w.date between :previousFrom::date and :previousTo::date))
 and (w.seat_id in(select seat_id from seats_filtered) or
     (:library::uuid is null and :floor::integer is null and :area::text is null))
), errors as (
 select 'MISSING_REFERENCE' code,reservation_id::text id from src where library_id is null or not valid_user or not valid_library
 union all select 'INVALID_INTERVAL',reservation_id::text from src where start_time>=end_time
 union all select 'MISSING_PARENT',s.reservation_id::text from src s left join src p on p.reservation_id=s.parent_id where s.parent_id is not null and p.reservation_id is null
 union all select 'CHAIN_IDENTITY_MISMATCH',s.reservation_id::text from src s join src p on p.reservation_id=s.parent_id
 where row(s.user_id,s.seat_id,s.library_id,s.date) is distinct from row(p.user_id,p.seat_id,p.library_id,p.date)
 union all select 'RENEWAL_CYCLE',reservation_id::text from chains where cycle
 union all select 'MISSING_ROOT',reservation_id::text from chains where root_id is null and not cycle
 union all select 'MISSING_CHECKIN',reservation_id::text from src where status in('CHECKED_IN','IN_USE','COMPLETED') and checkin_at is null
 union all select 'MISSING_COMPLETION',reservation_id::text from src where status='COMPLETED' and completed_at is null
 union all select 'REVERSED_ACTIONS',reservation_id::text from src where completed_at<checkin_at
 union all select 'MISSING_REFERENCE',waitlist_id::text from waits where library_id is null or not valid_user or not valid_library
 union all select 'INVALID_INTERVAL',waitlist_id::text from waits where start_time>=end_time
), segments as (
 select s.*,c.root_id,
 greatest((date+start_time) at time zone 'Asia/Shanghai',checkin_at) effective_start,
 least((date+end_time) at time zone 'Asia/Shanghai',completed_at,:asOf::timestamptz) effective_end
 from src s join chains c using(reservation_id)
 where status in('CHECKED_IN','IN_USE','COMPLETED') and checkin_at is not null
), renewed_roots as materialized (
 select distinct root_id from segments where parent_id is not null and root_id is not null
), ranges as (
 select root_id,range_agg(tstzrange(effective_start,effective_end,'[)')) usage_ranges,
 sum(extract(epoch from(effective_end-effective_start))) raw_seconds
 from segments where effective_end>effective_start and root_id in(select root_id from renewed_roots) group by root_id
), durations as (
 select *,coalesce((select sum(extract(epoch from(upper(x)-lower(x)))) from unnest(usage_ranges) x),0) exact_seconds from ranges
 union all
 -- A root without checked-in descendants has one interval: no grouped range union is needed.
 select root_id,case when :hours::boolean then tstzmultirange(tstzrange(effective_start,effective_end,'[)')) else '{}'::tstzmultirange end usage_ranges,
 extract(epoch from(effective_end-effective_start)) raw_seconds,extract(epoch from(effective_end-effective_start)) exact_seconds
 from segments where parent_id is null and effective_end>effective_start and root_id not in(select root_id from renewed_roots)
), roots as materialized (
 -- Counts and distinct users do not need timestamps or materialized usage intervals.
 select r.reservation_id,r.user_id,r.library_id,r.date,r.status,
 r.status in('CHECKED_IN','IN_USE','COMPLETED') and r.checkin_at is not null checked
 from src r where r.parent_id is null and r.selected
), hour_sessions as (
 select r.reservation_id,r.library_id,r.date,d.usage_ranges
 from roots r join durations d on d.root_id=r.reservation_id where :hours::boolean
), period_ranges as (
 select :from::date from_day,:to::date to_day
 union select :previousFrom::date,:previousTo::date where :previousFrom::date is not null
), user_counts as (
 select p.from_day,p.to_day,s.library_id,s.date,null::date bucket_date,count(distinct s.user_id)::bigint users
 from period_ranges p join roots s on s.date between p.from_day and p.to_day
 where s.checked
 group by p.from_day,p.to_day, grouping sets ((s.library_id,s.date),(s.library_id),(s.date),())
 union all
 -- DAY buckets reuse the daily counts above; only other grains need independent bucket deduplication.
 select p.from_day,p.to_day,s.library_id,null::date date,b.bucket_date,count(distinct s.user_id)::bigint users
 from period_ranges p join roots s on s.date between p.from_day and p.to_day
 cross join lateral (select date_trunc(:grain::text,s.date::timestamp)::date bucket_date) b
 where s.checked and :grain::text<>'day'
 group by p.from_day,p.to_day, grouping sets ((b.bucket_date),(s.library_id,b.bucket_date))
), contributions as (
 select library_id,date,count(*)::bigint roots,
 count(*) filter(where checked)::bigint checked,
 count(*) filter(where status='NO_SHOW')::bigint no_show,count(*) filter(where status='ACTIVE')::bigint active,
 count(*) filter(where status='CANCELLED')::bigint cancelled,0::bigint seconds,
 0::bigint converted,0::bigint expired,0::bigint pending from roots group by library_id,date
 union all
 -- Floor each root's merged duration before summing, exactly as the metric contract requires.
 select r.library_id,r.date,0,0,0,0,0,sum(floor(d.exact_seconds))::bigint,0,0,0
 from roots r join durations d on d.root_id=r.reservation_id group by r.library_id,r.date
 union all
 select library_id,date,0,0,0,0,0,0,count(*) filter(where status='CONVERTED'),
 count(*) filter(where status='EXPIRED'),count(*) filter(where status in('WAITING','NOTIFIED')) from waits group by library_id,date
), daily as (
 select library_id,date,sum(roots)::bigint roots,sum(checked)::bigint checked,sum(no_show)::bigint no_show,
 sum(active)::bigint active,sum(cancelled)::bigint cancelled,sum(seconds)::bigint seconds,
 sum(converted)::bigint converted,sum(expired)::bigint expired,sum(pending)::bigint pending
 from contributions group by library_id,date
), pieces as (
 select s.reservation_id,s.library_id,s.date,h.slot,
 sum(extract(epoch from(least(upper(x),h.start_at+interval '1 hour')-greatest(lower(x),h.start_at)))) micros
 from hour_sessions s cross join lateral(select n as slot,(s.date+make_time(n,0,0)) at time zone 'Asia/Shanghai' start_at from generate_series(0,23) n) h
 join lateral unnest(s.usage_ranges) x on lower(x)<h.start_at+interval '1 hour' and upper(x)>h.start_at
 where :hours::boolean group by s.reservation_id,s.library_id,s.date,h.slot
), cumulative as (
 select *,sum(micros) over(partition by reservation_id order by slot rows unbounded preceding) total from pieces
), hourly as (
 select library_id,date,slot,sum(floor(total)-floor(total-micros))::bigint seconds from cumulative group by library_id,date,slot
), issues as (
 select e.code,'ERROR' severity,coalesce(s.date,w.date) date,count(distinct e.id)::bigint count from errors e left join src s on s.reservation_id::text=e.id left join waits w on w.waitlist_id::text=e.id group by e.code,coalesce(s.date,w.date)
 union all select 'OVERLAPPING_USAGE','WARN',s.date,count(*) from durations d join src s on s.reservation_id=d.root_id where raw_seconds>exact_seconds group by s.date
)
select jsonb_build_object(
 'userCounts',coalesce((select jsonb_agg(to_jsonb(u)) from user_counts u),'[]'::jsonb),
 'daily',coalesce((select jsonb_agg(to_jsonb(d)) from daily d),'[]'::jsonb),
 'hours',coalesce((select jsonb_agg(to_jsonb(h)) from hourly h),'[]'::jsonb),
 'issues',coalesce((select jsonb_agg(to_jsonb(i)) from issues i),'[]'::jsonb))::text
