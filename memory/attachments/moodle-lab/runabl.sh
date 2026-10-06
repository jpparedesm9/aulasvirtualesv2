#!/bin/bash
S=/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad
cd $S
for v in 0 1 2 3 4 5; do
  echo V$v > abl.txt
  if [ $v -ge 4 ]; then (cd src/moodle && php -d max_input_vars=6000 ../../mucredis.php on >/dev/null 2>&1); else (cd src/moodle && php -d max_input_vars=6000 ../../mucredis.php off >/dev/null 2>&1); fi
  (cd src/moodle && php -d max_input_vars=6000 admin/cli/purge_caches.php >/dev/null 2>&1)
  redis-cli flushall >/dev/null
  rm -rf moodledata/sessions/* 2>/dev/null
  ./runcfg2.sh abl$v 8 120 2000 50 70
  echo "V$v listo $(date +%T)"
done
echo V0 > abl.txt; (cd src/moodle && php -d max_input_vars=6000 ../../mucredis.php off >/dev/null 2>&1); touch done_abl
