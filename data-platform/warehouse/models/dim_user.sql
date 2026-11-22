select user_id,department,role,status from {{ input_table('users') }}
