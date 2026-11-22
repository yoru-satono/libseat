-- depends_on: {{ ref('quality_usage') }}
with ranges as (
 select root_id,coalesce(range_agg(case when effective_end>effective_start then
  tstzrange(effective_start,effective_end,'[)') end),'{}'::tstzmultirange) usage_ranges
 from {{ ref('dwd_reservation_segment') }} group by root_id
), totals as (
 select root_id,usage_ranges,coalesce((select sum(extract(epoch from (upper(x)-lower(x)))*1000000)
  from unnest(usage_ranges) x),0)::bigint total_microseconds from ranges
)
select r.root_id,r.user_id,r.seat_id,r.library_id,r.business_date,r.floor,r.area,r.department,
 r.status root_status,r.is_checked,t.usage_ranges,t.total_microseconds,
 floor(t.total_microseconds::numeric/1000000)::bigint usage_seconds
from {{ ref('dwd_reservation_segment') }} r join totals t using(root_id) where r.is_root
