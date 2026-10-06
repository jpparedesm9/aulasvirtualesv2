<?php
// Uso: php -d max_input_vars=6000 bk_restore.php <file.mbz> <new|adding|deleting> <shortname|courseid> [users 1|0] [capturedir]
// - new: crea curso vacío LIVE_bk_* y restaura (TARGET_NEW_COURSE)
// - adding / deleting: restaura en el curso existente <courseid> (TARGET_EXISTING_ADDING / TARGET_EXISTING_DELETING)
// Ejecuta el plan task a task midiendo tiempo/consultas, y vuelca backup_ids_temp antes del paso final (que lo borra).
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/backup/util/includes/restore_includes.php');
\core\session\manager::set_user(get_admin());
[$script,$mbz,$mode,$arg]=$argv; $users=isset($argv[4])?(int)$argv[4]:1; $capdir=$argv[5]??null;
$t0=microtime(true);
$tmp=basename($mbz,'.mbz').'_'.uniqid();
$path=$CFG->tempdir.'/backup/'.$tmp; check_dir_exists($path);
get_file_packer('application/vnd.moodle.backup')->extract_to_pathname($mbz,$path);
$t_unzip=microtime(true);
if($mode==='new'){ $cid=restore_dbops::create_new_course("LIVE_bk_$arg","LIVE_bk_$arg",1); $target=backup::TARGET_NEW_COURSE; }
else { $cid=(int)$arg; $target=$mode==='adding'?backup::TARGET_EXISTING_ADDING:backup::TARGET_EXISTING_DELETING; }
$rc=new restore_controller($tmp,$cid,backup::INTERACTIVE_NO,backup::MODE_GENERAL,get_admin()->id,$target);
if($rc->get_status()==backup::STATUS_REQUIRE_CONV){ $rc->convert(); }
$plan=$rc->get_plan();
if($plan->setting_exists('users')) $plan->get_setting('users')->set_value($users);

$ok=$rc->execute_precheck(true);
if(!$ok){ print_r($rc->get_precheck_results()); }
$t_pre=microtime(true);
$backupid=$rc->get_restoreid(); echo "restoreid=$backupid courseid=$cid\n";
if($target==backup::TARGET_EXISTING_DELETING){ restore_dbops::delete_course_content($cid,['keep_roles_and_enrolments'=>0,'keep_groups_and_groupings'=>0,'userid'=>get_admin()->id]); }
$timings=[]; $tasks=$plan->get_tasks(); $n=count($tasks);
$rc->set_status(backup::STATUS_AWAITING);
$tw=0; foreach($tasks as $tk){ $tw+=$tk->get_weight(); }


// Equivale a restore_controller::execute_plan(): marca 'restaurando' (grade_grade::notify_changed y pagelib lo consultan para no disparar finalización/bloques)
$rp=new ReflectionProperty('restore_controller','executing'); $rp->setAccessible(true); $rp->setValue(null,1);
$q0=$DB->perf_get_queries();
foreach($tasks as $i=>$task){
  $task->build();
  if($i==$n-1){ // tarea final: ejecutar todos los steps salvo el último (drop_and_clean_temp_stuff)
     $steps=$task->get_steps(); $last=array_pop($steps);
     foreach($steps as $s){ $a=microtime(true); $s->execute(); $timings[]=[get_class($task).'::'.get_class($s),microtime(true)-$a]; }
     if($capdir){ // volcado del mapa viejo->nuevo
        check_dir_exists($capdir);
        $rows=$DB->get_recordset_sql("select itemname,itemid,newitemid,parentitemid from {backup_ids_temp} where backupid=? order by itemname,itemid",[$backupid]);
        $fh=fopen("$capdir/ids_temp.tsv",'w'); fwrite($fh,"itemname\titemid\tnewitemid\tparentitemid\n");
        foreach($rows as $r){ fwrite($fh,"$r->itemname\t$r->itemid\t$r->newitemid\t$r->parentitemid\n"); } $rows->close(); fclose($fh);
        $sum=$DB->get_records_sql("select itemname, count(*) n, sum(case when newitemid is not null and newitemid<>0 then 1 else 0 end) mapped, sum(case when newitemid<>itemid and newitemid is not null then 1 else 0 end) changed from {backup_ids_temp} where backupid=? group by itemname order by n desc",[$backupid]);
        $fh=fopen("$capdir/ids_temp_summary.tsv",'w'); fwrite($fh,"itemname\tfilas\tcon_newitemid\tid_distinto\n"); foreach($sum as $r) fwrite($fh,"$r->itemname\t$r->n\t$r->mapped\t$r->changed\n"); fclose($fh);
     }
     $a=microtime(true); $last->execute(); $timings[]=[get_class($task).'::'.get_class($last),microtime(true)-$a];
  } else { $a=microtime(true); $task->execute(); $timings[]=[get_class($task),microtime(true)-$a]; }
}

$rp->setValue(null,0);
$rc->set_status(backup::STATUS_FINISHED_OK);
$t3=microtime(true);
$by=[]; foreach($timings as [$k,$v]){ $by[$k]=($by[$k]??0)+$v; } arsort($by);
echo "-- top tareas/steps (s)\n"; $i=0; foreach($by as $k=>$v){ printf("  %-70s %.2f\n",$k,$v); if(++$i>=14)break; }
printf("unzip=%.2fs precheck=%.2fs execute=%.2fs total=%.2fs queries=%d peak_mem=%.0fMB maxrss=%.0fMB\n",$t_unzip-$t0,$t_pre-$t_unzip,$t3-$t_pre,$t3-$t0,$DB->perf_get_queries()-$q0,memory_get_peak_usage(true)/1048576,getrusage()['ru_maxrss']/1024);
$rc->destroy(); fulldelete($path);
