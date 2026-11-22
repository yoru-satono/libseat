-- depends_on: {{ ref('quality_base') }}
with recursive walk as (
 select reservation_id origin,reservation_id node,parent_id,array[reservation_id] path,false cycle
 from {{ input_table('reservations') }}
 union all
 select w.origin,p.reservation_id,p.parent_id,w.path||p.reservation_id,p.reservation_id=any(w.path)
 from walk w join {{ input_table('reservations') }} p on w.parent_id=p.reservation_id
 where not w.cycle
)
select origin reservation_id,(max(node::text) filter(where parent_id is null))::uuid root_id,
 bool_or(cycle) is_cycle from walk group by origin
