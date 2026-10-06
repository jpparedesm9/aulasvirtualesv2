#!/bin/bash
# Uso: bk_snapshot.sh <salida.tsv>   -> conteo exacto de filas de TODAS las tablas mdl_*
export PGPASSWORD=moodle
psql -h127.0.0.1 -U moodle moodle -At -F$'\t' -c "select table_name, (xpath('/row/c/text()', query_to_xml(format('select count(*) as c from %I', table_name), false, true, '')))[1]::text::bigint from information_schema.tables where table_schema='public' and table_name like 'mdl\_%' order by 1" > "$1"
wc -l "$1"
