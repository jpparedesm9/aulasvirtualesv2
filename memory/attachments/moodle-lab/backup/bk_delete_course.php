<?php
// Uso: php bk_delete_course.php <courseid> [norecyclebin=0|1]  -> delete_course() midiendo tiempo, consultas y memoria.
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/course/lib.php');
\core\session\manager::set_user(get_admin());
$cid=(int)$argv[1];
if(!empty($argv[2])){ $CFG->forced_plugin_settings['tool_recyclebin']=['coursebinenable'=>0,'categorybinenable'=>0]; }
$q0=$DB->perf_get_queries(); $t=microtime(true);
$r=delete_course($cid,false);
printf("delete_course(%d)=%s %.2fs queries=%d peak=%.0fMB\n",$cid,var_export($r,true),microtime(true)-$t,$DB->perf_get_queries()-$q0,memory_get_peak_usage(true)/1048576);
fix_course_sortorder();
