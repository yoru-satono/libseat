-- Current seat dimensions and target business dates, exactly as the online metrics query.
with scoped as (
 select w.waitlist_id from waitlists w join seats s using(seat_id)
 where w.date between :from::date and :to::date
 and (:library::uuid is null or s.library_id=:library::uuid)
 and (:floor::integer is null or s.floor=:floor::integer)
 and (:area::text is null or s.area::text=:area)
), processes as (
 select w.waitlist_id,
 min(e.occurred_at) filter(where event_type='CREATED') created,
 min(e.occurred_at) filter(where event_type='TERMINATED') terminal,
 coalesce(bool_or(event_type='NOTIFIED'),false) notified,
 max(terminal_reason) reason,max(conversion_source) source
 from scoped w left join waitlist_events e on e.waitlist_id=w.waitlist_id and e.occurred_at<=:asOf::timestamptz
 group by w.waitlist_id
)
select jsonb_build_object(
 'startedAt',(select started_at from waitlist_collection_config where singleton),
 'complete',count(*) filter(where created is not null),
 'incomplete',count(*) filter(where created is null),
 'reasons',(select coalesce(jsonb_object_agg(reason,n),'{}'::jsonb) from
   (select reason,count(*) n from processes where created is not null and terminal is not null group by reason) r),
 'terminalNotified',count(*) filter(where created is not null and notified and terminal is not null),
 'convertedNotified',count(*) filter(where created is not null and notified and reason='CONVERTED'),
 'confirm',count(*) filter(where created is not null and notified and reason='CONVERTED' and source='WAITLIST_CONFIRM'),
 'match',count(*) filter(where created is not null and notified and reason='CONVERTED' and source='RESERVATION_MATCH'),
 'pendingNotified',count(*) filter(where created is not null and notified and terminal is null),
 'terminalSamples',count(*) filter(where created is not null and terminal is not null),
 'conversionSamples',count(*) filter(where created is not null and reason='CONVERTED'),
 'terminationMinutes',avg(extract(epoch from(terminal-created))/60) filter(where created is not null and terminal is not null),
 'conversionMinutes',avg(extract(epoch from(terminal-created))/60) filter(where created is not null and reason='CONVERTED')
)::text from processes
