#!/bin/bash
# Uso: bk_poll_controllers.sh <id_backup_ctrl> <id_restore_ctrl> <segundos>  -> traza (t, estado, progreso) de los controllers cada 0.5 s
export PGPASSWORD=moodle; end=$((SECONDS+$3)); s=$(date +%s.%N)
while [ $SECONDS -lt $end ]; do
 echo "$(echo "$(date +%s.%N) - $s" | bc | cut -c1-5)s $(psql -h127.0.0.1 -U moodle moodle -At -F' ' -c "select id,operation,status,round(progress::numeric,3) from mdl_backup_controllers where id in ($1,$2) order by id" | tr '\n' ';')"
 sleep 0.5; done
