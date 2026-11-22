{% macro input_table(name) -%}
{{ adapter.quote(target.schema) }}.{{ adapter.quote('input_' ~ name) }}
{%- endmacro %}
{% macro dates() -%}
{{ adapter.quote(target.schema) }}.scope_dates
{%- endmacro %}
{% macro cutoff() -%}
'{{ var("as_of") }}'::timestamptz
{%- endmacro %}
