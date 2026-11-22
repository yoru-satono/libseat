{% test no_critical(model) %}select * from {{ model }} where severity='ERROR'{% endtest %}
{% test no_warnings(model) %}select * from {{ model }} where severity='WARN'{% endtest %}
