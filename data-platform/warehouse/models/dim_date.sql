select business_date,extract(year from business_date)::int as "year",extract(month from business_date)::int as "month",
 extract(day from business_date)::int as "day",extract(isodow from business_date)::int weekday,
 extract(isodow from business_date)>=6 weekend from {{ dates() }}
