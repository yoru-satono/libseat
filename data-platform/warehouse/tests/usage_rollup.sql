with hours as (select library_id,business_date,sum(usage_seconds) seconds from {{ ref('dws_library_hour') }} group by 1,2),
 sessions as (select library_id,business_date,sum(usage_seconds) seconds from {{ ref('dwd_usage_session') }} group by 1,2)
select a.library_id,a.business_date from {{ ref('ads_library_dashboard') }} a
left join hours h using(library_id,business_date) left join sessions s using(library_id,business_date)
where a.usage_seconds<>coalesce(h.seconds,0) or a.usage_seconds<>coalesce(s.seconds,0)
