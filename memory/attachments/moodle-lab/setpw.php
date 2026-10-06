<?php
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
$h=hash_internal_user_password('Pass1234!x'); $DB->execute("UPDATE {user} SET password=? WHERE username LIKE 'load%'",[$h]); echo "ok ".$DB->count_records_select('user',"username LIKE 'load%' AND password=?",[$h])."\n";
