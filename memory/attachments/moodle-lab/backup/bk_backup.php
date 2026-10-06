<?php
// Uso: php -d max_input_vars=6000 bk_backup.php <courseid> <users 0|1> <outfile.mbz>
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/backup/util/includes/backup_includes.php');
\core\session\manager::set_user(get_admin());
[$script,$cid,$users,$out]=$argv;
$t0=microtime(true);
$bc=new backup_controller(backup::TYPE_1COURSE,(int)$cid,backup::FORMAT_MOODLE,backup::INTERACTIVE_NO,backup::MODE_GENERAL,get_admin()->id);
$plan=$bc->get_plan();
$plan->get_setting('users')->set_value((int)$users);
$plan->get_setting('anonymize')->set_value(0);
$bc->set_status(backup::STATUS_AWAITING);
$t1=microtime(true);
$bc->execute_plan();
$res=$bc->get_results(); $f=$res['backup_destination'];
$f->copy_content_to($out);
$t2=microtime(true);
printf("backupid=%s plan_build=%.2fs execute=%.2fs size=%d peak_mem=%.1fMB maxrss=%.0fMB cpu_user=%.1fs cpu_sys=%.1fs\n",$bc->get_backupid(),$t1-$t0,$t2-$t1,filesize($out),memory_get_peak_usage(true)/1048576,getrusage()["ru_maxrss"]/1024,getrusage()["ru_utime.tv_sec"]+getrusage()["ru_utime.tv_usec"]/1e6,getrusage()["ru_stime.tv_sec"]+getrusage()["ru_stime.tv_usec"]/1e6);
$bc->destroy();
