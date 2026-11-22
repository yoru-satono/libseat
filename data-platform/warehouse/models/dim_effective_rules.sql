select l.library_id,r.rule_id,case when r.library_id is null then 'GLOBAL' else 'LIBRARY' end::text effective_scope,
{% for name in ['open_time_start','open_time_end','advance_days_max','single_min_minutes','single_max_hours','daily_max_hours','checkin_early_minutes','checkin_late_minutes','no_show_threshold','suspend_days'] %}
 r.{{name}}{% if not loop.last %},{% endif %}
{% endfor %}
from {{ ref('dim_library') }} l
join lateral (select * from {{ input_table('system_rules') }} x
 where x.library_id=l.library_id or x.library_id is null order by x.library_id nulls last limit 1) r on true
