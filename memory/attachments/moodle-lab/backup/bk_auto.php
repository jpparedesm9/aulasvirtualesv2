<?php
// Uso: php bk_auto.php <courseid>  -> invoca backup_cron_automated_helper::launch_automated_backup() solo para ese curso (lo que hace course_backup_task), sin activar el ajuste global backup_auto_active.
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/backup/util/includes/backup_includes.php'); require_once($CFG->dirroot.'/backup/util/helper/backup_cron_helper.class.php');
\core\session\manager::set_user(get_admin());
$course=get_course((int)$argv[1]); $t=microtime(true);
$st=\backup_cron_automated_helper::launch_automated_backup($course,time(),get_admin()->id);
printf("launch_automated_backup(%d)=status %s (OK=1) %.2fs peak=%.0fMB\n",$course->id,$st,microtime(true)-$t,memory_get_peak_usage(true)/1048576);
$ctx=context_course::instance($course->id);
foreach($DB->get_records_sql("select id,filearea,filename,filesize,timecreated from {files} where contextid=? and component='backup' and filename<>'.'",[$ctx->id]) as $f) echo "  file ".json_encode($f)."\n";
$r=\backup_cron_automated_helper::remove_excess_backups($course,time()); echo "remove_excess_backups -> $r (max_kept=".get_config('backup','backup_auto_max_kept').")\n";
