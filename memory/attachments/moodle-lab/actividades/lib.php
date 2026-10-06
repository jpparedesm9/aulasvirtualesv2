<?php
// Biblioteca común de los experimentos de actividades (huella en BD).
define('CLI_SCRIPT', true);
require('/ruta/a/moodle/config.php');
require_once($CFG->libdir.'/gradelib.php'); require_once($CFG->dirroot.'/course/lib.php');
require_once($CFG->libdir.'/enrollib.php'); foreach(['lib','component_generator_base','module_generator','data_generator'] as $f) require_once($CFG->dirroot.'/lib/testing/generator/'.$f.'.php');
\core\session\manager::set_user(get_admin());
$GLOBALS['IGNORE']=['mdl_sessions','mdl_cache_flags','mdl_config_log','mdl_task_log','mdl_logstore_standard_log'];
function o($s){ file_put_contents(__DIR__.'/out/'.(getenv('ACT_OUT')?:basename($_SERVER['argv'][0],'.php')).'.txt',$s,FILE_APPEND); }
function snap(){ global $DB; $o=[]; foreach($DB->get_tables(false) as $t){ $o[$t]=$DB->count_records($t);} return $o; }
function snapmax(){ global $DB; $o=[]; foreach(['logstore_standard_log','task_adhoc','event','grade_grades_history','grade_items_history'] as $t){ $o[$t]=(int)$DB->get_field_sql("select coalesce(max(id),0) from {".$t."}"); } return $o; }
$GLOBALS['T0']=[];
function begin($label){ global $DB; $GLOBALS['T0']=['label'=>$label,'s'=>snap(),'m'=>snapmax(),'t'=>microtime(true),'r'=>$DB->perf_get_reads(),'w'=>$DB->perf_get_writes(),'cpu'=>getrusage()]; }
function end_($extra=true){ global $DB; get_log_manager()->dispose(); if(empty($GLOBALS['T0'])){ $GLOBALS['T0']=unserialize(file_get_contents(__DIR__.'/out/state.ser')); } $T=$GLOBALS['T0']; $s=snap(); $t=microtime(true)-$T['t']; $ru=getrusage();
 $cpu=($ru['ru_utime.tv_sec']-$T['cpu']['ru_utime.tv_sec'])+($ru['ru_utime.tv_usec']-$T['cpu']['ru_utime.tv_usec'])/1e6+($ru['ru_stime.tv_sec']-$T['cpu']['ru_stime.tv_sec'])+($ru['ru_stime.tv_usec']-$T['cpu']['ru_stime.tv_usec'])/1e6;
 o("\n### {$T['label']}  [{$t}s wall, ".round($cpu,2)."s cpu, reads=".($DB->perf_get_reads()-$T['r'])." writes=".($DB->perf_get_writes()-$T['w'])."]\n");
 foreach($s as $k=>$v){ $d=$v-($T['s'][$k]??0); if($d && !in_array('mdl_'.substr($k,strlen($GLOBALS['CFG']->prefix)),$GLOBALS['IGNORE'])) { o(sprintf("  %-40s %+d (now %d)\n", preg_replace('/^'.$GLOBALS['CFG']->prefix.'/','',$k),$d,$v));} }
 // logs
 $logs=$DB->get_records_sql("select eventname,count(*) c from {logstore_standard_log} where id>? group by eventname order by min(id)",[$T['m']['logstore_standard_log']]);
 if($logs){ o("  LOG: "); foreach($logs as $l) o($l->eventname." x{$l->c}; "); o("\n"); }
 $ad=$DB->get_records_sql("select classname,count(*) c from {task_adhoc} where id>? group by classname",[$T['m']['task_adhoc']]);
 if($ad){ o("  ADHOC nuevas: "); foreach($ad as $l) o("{$l->classname} x{$l->c}; "); o("\n"); }
 $ev=$DB->get_records_sql("select id,name,eventtype,modulename,instance,courseid,groupid,userid,timestart,timeduration from {event} where id>?",[$T['m']['event']]);
 foreach($ev as $e) o("  EVENT#{$e->id}: {$e->name} type={$e->eventtype} mod={$e->modulename}/{$e->instance} user={$e->userid} group={$e->groupid} start=".($e->timestart?date('Y-m-d H:i',$e->timestart):0)." dur={$e->timeduration}\n");
}
function dump($sql,$p=[]){ global $DB; $rs=$DB->get_recordset_sql($sql,$p); foreach($rs as $r){ o('  '.json_encode($r,JSON_UNESCAPED_UNICODE)."\n"); } $rs->close(); }
function gen(){ static $g; if(!$g)$g=new testing_data_generator(); return $g; }
function act_course($sn='LIVE_act_1',$fresh=false){ global $DB; $c=$DB->get_record('course',['shortname'=>$sn]); if($c&&$fresh){ delete_course($c,false); $c=false; } if($c)return $c;
 $c=create_course((object)['fullname'=>$sn,'shortname'=>$sn,'category'=>1,'format'=>'topics','numsections'=>4,'enablecompletion'=>1,'startdate'=>time()-86400]); return $c; }
function act_user($n){ global $DB,$CFG; $u=$DB->get_record('user',['username'=>$n]); if($u)return $u;
 require_once($CFG->dirroot.'/user/lib.php'); $o=(object)['username'=>$n,'password'=>'Pass1234!x','firstname'=>ucfirst($n),'lastname'=>'Act','email'=>$n.'@example.test','confirmed'=>1,'mnethostid'=>$CFG->mnet_localhost_id,'auth'=>'manual','lang'=>'en','timezone'=>'UTC'];
 $id=user_create_user($o,true,false); return $DB->get_record('user',['id'=>$id]); }
function enrol_act($u,$c,$role){ global $DB; $m=enrol_get_plugin('manual'); $i=$DB->get_record('enrol',['courseid'=>$c->id,'enrol'=>'manual']);
 if(!$i){ $m->add_instance($c); $i=$DB->get_record('enrol',['courseid'=>$c->id,'enrol'=>'manual']); }
 $r=$DB->get_field('role','id',['shortname'=>$role]); $m->enrol_user($i,$u->id,$r); }
function addmod($modname,$c,$fields=[],$section=1){ global $DB;
 $g=gen(); $rec=array_merge(['course'=>$c->id,'section'=>$section],$fields); return $g->create_module($modname,$rec); }
function as_user($u){ \core\session\manager::set_user(is_object($u)?$u:$GLOBALS['DB']->get_record('user',['username'=>$u])); }
function as_admin(){ \core\session\manager::set_user(get_admin()); }
function act_setup($sn){ $c=act_course($sn,true); enrol_act(act_user('act_teacher'),$c,'editingteacher'); foreach(range(1,4) as $i) enrol_act(act_user("act_s$i"),$c,'student'); return $c; }
