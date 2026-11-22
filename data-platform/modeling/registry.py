"""Explicit serving schemas: dbt may only build in its private work schema."""
from dataclasses import dataclass


@dataclass(frozen=True)
class Model:
    name: str
    relation: str
    definition: str
    keys: tuple
    partitioned: bool = False

    @property
    def fields(self):
        return tuple(tuple(item.split(":")) for item in self.definition.split())

    @property
    def columns(self):
        return tuple(n for n, _ in self.fields)


SEAT = "seat_id:uuid library_id:uuid seat_no:text floor:smallint area:text status:text has_computer:boolean has_power:boolean has_window:boolean"
RULE = "library_id:uuid rule_id:bigint effective_scope:text open_time_start:time open_time_end:time advance_days_max:smallint single_min_minutes:smallint single_max_hours:smallint daily_max_hours:smallint checkin_early_minutes:smallint checkin_late_minutes:smallint no_show_threshold:smallint suspend_days:smallint"
GRAIN = "library_id:uuid business_date:date floor:smallint area:text"
COUNTS = "root_reservation_count:bigint checked_root_count:bigint no_show_root_count:bigint active_root_count:bigint cancelled_root_count:bigint usage_seconds:bigint converted_waitlist_count:bigint expired_waitlist_count:bigint pending_waitlist_count:bigint"
META = "_model_run_id:uuid _input_run_id:uuid _as_of:timestamptz _generated_at:timestamptz"
MODELS = (
    Model("dim_date", "dim.date", "business_date:date year:integer month:integer day:integer weekday:integer weekend:boolean", ("business_date",)),
    Model("dim_library", "dim.library", "library_id:uuid name:text", ("library_id",)),
    Model("dim_seat", "dim.seat", SEAT, ("seat_id",)),
    Model("dim_user", "dim.user_profile", "user_id:uuid department:text role:text status:text", ("user_id",)),
    Model("dim_effective_rules", "dim.library_rules", RULE, ("library_id",)),
    Model("dwd_reservation_segment", "dwd.reservation_segment", "reservation_id:uuid parent_id:uuid root_id:uuid user_id:uuid seat_id:uuid library_id:uuid business_date:date start_time:time end_time:time status:text checkin_at:timestamptz completed_at:timestamptz floor:smallint area:text department:text effective_start:timestamptz effective_end:timestamptz is_root:boolean is_checked:boolean", ("reservation_id",), True),
    Model("dwd_usage_session", "dwd.usage_session", "root_id:uuid user_id:uuid seat_id:uuid library_id:uuid business_date:date floor:smallint area:text department:text root_status:text is_checked:boolean usage_ranges:tstzmultirange total_microseconds:bigint usage_seconds:bigint", ("root_id",), True),
    Model("dwd_waitlist", "dwd.waitlist", "waitlist_id:uuid user_id:uuid seat_id:uuid library_id:uuid business_date:date floor:smallint area:text status:text converted:boolean expired:boolean pending:boolean", ("waitlist_id",), True),
    Model("dws_library_day", "dws.library_day", GRAIN+" "+COUNTS, ("library_id", "business_date", "floor", "area"), True),
    Model("dws_library_hour", "dws.library_hour", GRAIN+" hour:integer usage_seconds:bigint", ("library_id", "business_date", "floor", "area", "hour"), True),
    Model("ads_library_dashboard", "ads.library_dashboard", "library_id:uuid business_date:date "+COUNTS+" usage_minutes:numeric(30,8) checkin_numerator:bigint checkin_denominator:bigint no_show_numerator:bigint no_show_denominator:bigint waitlist_numerator:bigint waitlist_denominator:bigint checkin_rate:numeric(18,8) no_show_rate:numeric(18,8) waitlist_conversion_rate:numeric(18,8)", ("library_id", "business_date"), True),
)
SNAPSHOTS = (("dim_seat", "dim.seat_daily_snapshot", SEAT, "seat_id"),
             ("dim_effective_rules", "dim.library_rule_daily_snapshot", RULE, "library_id"))
