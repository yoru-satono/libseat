select seat_id,library_id,seat_no,floor,area,status,has_computer,has_power,has_window from {{ input_table('seats') }}
