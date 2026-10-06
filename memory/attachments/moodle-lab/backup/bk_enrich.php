<?php
// Uso: php bk_enrich.php <courseid>  -> enriquece un curso LIVE_bk_* con fechas (eventos de calendario), finalización, restricciones (availability JSON), grupos y agrupamiento.
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/course/lib.php'); require_once($CFG->dirroot.'/lib/completionlib.php'); require_once($CFG->dirroot.'/group/lib.php');
require_once($CFG->dirroot.'/mod/quiz/lib.php'); require_once($CFG->dirroot.'/mod/assign/lib.php'); require_once($CFG->dirroot.'/calendar/lib.php');
\core\session\manager::set_user(get_admin());
$cid=(int)$argv[1]; $course=get_course($cid); $now=time();
$DB->set_field('course','enablecompletion',1,['id'=>$cid]);
$cms=$DB->get_records_sql("select cm.id,m.name modname,cm.instance,cm.section from {course_modules} cm join {modules} m on m.id=cm.module where cm.course=?",[$cid]);
$by=[]; foreach($cms as $c){ $by[$c->modname][]=$c; }
// fechas -> eventos
$quiz=$DB->get_record('quiz',['id'=>$by['quiz'][0]->instance]); $quiz->timeopen=$now+86400; $quiz->timeclose=$now+7*86400; $DB->update_record('quiz',$quiz); quiz_update_events($quiz);
$as=$DB->get_record('assign',['id'=>$by['assign'][0]->instance]); $as->duedate=$now+5*86400; $as->allowsubmissionsfromdate=$now; $as->gradingduedate=$now+9*86400; $DB->update_record('assign',$as);
$cmas=get_coursemodule_from_id("assign",$by["assign"][0]->id); require_once($CFG->dirroot."/mod/assign/locallib.php"); $ao=new assign(context_module::instance($cmas->id),$cmas,$course); $ao->update_calendar($cmas->id);
$ev=new stdClass; $ev->name='Evento manual de curso'; $ev->description='';$ev->format=1;$ev->courseid=$cid;$ev->groupid=0;$ev->userid=0;$ev->modulename='';$ev->instance=0;$ev->eventtype='course';$ev->timestart=$now+3*86400;$ev->timeduration=3600;$ev->visible=1;
calendar_event::create($ev,false);
// finalización: página (ver), quiz (calificación), assign (ver)
$pg=$by['page'][0]; $qz=$by['quiz'][0]; $asg=$by['assign'][0];
foreach([[$pg,2,'completionview',1],[$asg,2,'completionview',1],[$qz,2,'completionusegrade',1]] as [$c,$comp,$f,$v]){ $DB->set_field('course_modules','completion',$comp,['id'=>$c->id]); $DB->set_field('course_modules','completionview',$f=='completionview'?1:0,['id'=>$c->id]); if($f=='completionusegrade') $DB->set_field('course_modules','completiongradeitemnumber',0,['id'=>$c->id]); }
// restricciones: página depende de completar quiz y de fecha; sección 2 depende de nota >= 50% en el assign
$gi=$DB->get_record('grade_items',['courseid'=>$cid,'itemmodule'=>'assign']);
$DB->set_field('course_modules','availability',json_encode(['op'=>'&','c'=>[['type'=>'completion','cm'=>(int)$qz->id,'e'=>1],['type'=>'date','d'=>'>=','t'=>$now-86400]],'showc'=>[true,true]]),['id'=>$pg->id]);
$DB->set_field('course_sections','availability',json_encode(['op'=>'&','c'=>[['type'=>'grade','id'=>(int)$gi->id,'min'=>50]],'showc'=>[false]]),['id'=>$pg->section]);
// grupos
$users=$DB->get_fieldset_sql("select ue.userid from {user_enrolments} ue join {enrol} e on e.id=ue.enrolid where e.courseid=? order by ue.userid limit 10",[$cid]);
$g1=groups_create_group((object)['courseid'=>$cid,'name'=>'Grupo A']); $g2=groups_create_group((object)['courseid'=>$cid,'name'=>'Grupo B']);
foreach($users as $i=>$u){ groups_add_member($i<5?$g1:$g2,$u); }
$gp=groups_create_grouping((object)['courseid'=>$cid,'name'=>'Agrupamiento 1']); groups_assign_grouping($gp,$g1); groups_assign_grouping($gp,$g2);
$DB->set_field('course_modules','groupmode',1,['id'=>$asg->id]); $DB->set_field('course_modules','groupingid',$gp,['id'=>$asg->id]);
rebuild_course_cache($cid,true);
// completion data: 30 usuarios ven la página / completan el quiz
$ci=new completion_info(get_course($cid)); $cmP=get_coursemodule_from_id('page',$pg->id);
foreach(array_slice($users,0,10) as $u){ $ci->set_module_viewed($cmP,$u); $ci->update_state($cmP,COMPLETION_COMPLETE,$u); }
// criterio de curso: completar la página
$data=new stdClass; $data->id=$cid; $data->criteria_activity=[$pg->id=>1]; $c=new completion_criteria_activity(); $c->update_config($data);
$o=[]; foreach(['event','course_completion_criteria','course_modules_completion','groups','groupings','groups_members','grouping'.'s_groups'] as $t){ if($DB->get_manager()->table_exists($t)) $o[]="$t=".$DB->count_records_select($t,$t=='course_modules_completion'?"coursemoduleid in (select id from {course_modules} where course=$cid)":(in_array($t,['groups_members','groupings_groups'])?"1=1":($t=='course_completion_criteria'||$t=='event'||$t=='groups'||$t=='groupings'?(($t=='groups'||$t=='groupings')?"courseid=$cid":(($t=='event')?"courseid=$cid":"course=$cid")):"1=1"))); }
echo implode(' ',$o),"\n";
