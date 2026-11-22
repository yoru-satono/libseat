select 'OVERLAPPING_USAGE'::text code,'WARN'::text severity,'reservations'::text entity,
 a.reservation_id::text record_id,a.business_date,
 ('root='||a.root_id||';other='||b.reservation_id)::text details
from {{ ref('dwd_reservation_segment') }} a join {{ ref('dwd_reservation_segment') }} b
 on a.root_id=b.root_id and a.reservation_id<b.reservation_id
where a.effective_end>a.effective_start and b.effective_end>b.effective_start
 and a.effective_start<b.effective_end and b.effective_start<a.effective_end
