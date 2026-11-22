select a.library_id,a.business_date from {{ ref('ads_library_dashboard') }} a
where a.root_reservation_count<>(select count(*) from {{ ref('dwd_reservation_segment') }} d where d.is_root and d.library_id=a.library_id and d.business_date=a.business_date)
or a.converted_waitlist_count+a.expired_waitlist_count+a.pending_waitlist_count<>(select count(*) from {{ ref('dwd_waitlist') }} w where w.library_id=a.library_id and w.business_date=a.business_date)
