select case when c.is_cycle then 'RENEWAL_CYCLE' else 'MISSING_ROOT' end::text code,
 'ERROR'::text severity,'reservations'::text entity,c.reservation_id::text record_id,r.date business_date,
 'root cannot be resolved'::text details
from {{ ref('chain_map') }} c join {{ input_table('reservations') }} r using(reservation_id)
where c.is_cycle or c.root_id is null
