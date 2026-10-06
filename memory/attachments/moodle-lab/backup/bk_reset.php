<?php
// Uso: php bk_reset.php <courseid> [shiftdays]  -> reset_course_userdata() sobre un curso LIVE_bk_*; muestra el status por componente, tiempo y conteos antes/después (vía bk_course_counts.php).
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/course/lib.php'); require_once($CFG->libdir.'/moodlelib.php');
\core\session\manager::set_user(get_admin());
$cid=(int)$argv[1]; $shift=(int)($argv[2]??0); $course=get_course($cid);
$d=new stdClass; $d->id=$cid; $d->reset_start_date_old=$course->startdate; $d->reset_start_date=$shift?($course->startdate+$shift*86400):$course->startdate;
$d->reset_events=1; $d->reset_notes=1; $d->reset_comments=1; $d->reset_completion=1; $d->delete_blog_associations=1; $d->reset_roles_overrides=0; $d->reset_roles_local=0;
$d->reset_gradebook_grades=1; $d->reset_gradebook_items=0; $d->reset_groups_remove=0; $d->reset_groups_members=1; $d->reset_groupings_remove=0; $d->reset_groupings_members=1;
$d->unenrol_users=[$DB->get_field('role','id',['shortname'=>'student'])]; $d->reset_end_date_old=$course->enddate; $d->reset_end_date=0;
$d->reset_quiz_attempts=1; $d->reset_assign_submissions=1; $d->reset_forum_all=1; $d->reset_forum_subscriptions=1; $d->reset_forum_track_prefs=1;
$q0=$DB->perf_get_queries(); $t=microtime(true); $st=reset_course_userdata($d);
printf("reset_course_userdata(%d) %.2fs queries=%d peak=%.0fMB\n",$cid,microtime(true)-$t,$DB->perf_get_queries()-$q0,memory_get_peak_usage(true)/1048576);
foreach($st as $s){ printf("  %-14s %-45s %s\n",$s['component'],$s['item'],$s['error']?'ERROR '.$s['error']:'ok'); }
