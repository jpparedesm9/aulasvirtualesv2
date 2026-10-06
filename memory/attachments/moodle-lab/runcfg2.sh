#!/bin/bash
# $1=nombre $2=workers $3=vus $4=think $5=secs_warm $6=secs_meas
cd /tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad
sed -i "s/^pm.max_children = .*/pm.max_children = $2/" /etc/php/8.3/fpm/pool.d/moodle.conf
kill -USR2 $(cat /run/php/php8.3-fpm.pid); sleep 3
touch /tmp/claude-0/mon.run; python3 mon3.py mon_$1.csv & 
date +%s.%N > t0_$1.txt
node load.js "[{\"vus\":$3,\"secs\":$5},{\"vus\":$3,\"secs\":$6}]" $4 > res_$1.json 2> res_$1.err
rm -f /tmp/claude-0/mon.run; sleep 3
