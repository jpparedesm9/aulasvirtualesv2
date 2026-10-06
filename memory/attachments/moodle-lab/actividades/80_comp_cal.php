<?php
require __DIR__.'/lib.php';
require_once($CFG->libdir.'/completionlib.php'); require_once($CFG->dirroot.'/mod/assign/locallib.php'); require_once($CFG->dirroot.'/mod/forum/lib.php'); require_once($CFG->dirroot.'/completion/criteria/completion_criteria_activity.php');
$c=act_setup('LIVE_act_comp'); $t=act_user('act_teacher'); $s1=act_user('act_s1'); $s2=act_user('act_s2');
$now=time(); $d=86400;
// ---------- calendario: crear actividades con fechas
begin('E1 crear actividades con fechas: assign, quiz, forum(duedate), choice, lesson, workshop -> tabla event');
$a=addmod('assign',$c,['name'=>'CAL_ASSIGN','duedate'=>$now+3*$d,'gradingduedate'=>$now+6*$d,'allowsubmissionsfromdate'=>$now-3600,'cutoffdate'=>$now+4*$d,'assignsubmission_onlinetext_enabled'=>1,'completion'=>2,'completionview'=>1,'completionusegrade'=>1,'completionsubmit'=>1,'grade'=>100]);
$q=addmod('quiz',$c,['name'=>'CAL_QUIZ','timeopen'=>$now+1*$d,'timeclose'=>$now+2*$d,'grade'=>10,'sumgrades'=>0]);
$f=addmod('forum',$c,['name'=>'CAL_FORUM','duedate'=>$now+5*$d,'cutoffdate'=>$now+6*$d,'type'=>'general','completion'=>2,'completionview'=>1,'completionposts'=>0,'completiondiscussions'=>1]);
$ch=addmod('choice',$c,['name'=>'CAL_CHOICE','timeopen'=>$now+1*$d,'timeclose'=>$now+2*$d,'option'=>['a','b']]);
$l=addmod('lesson',$c,['name'=>'CAL_LESSON','available'=>$now+1*$d,'deadline'=>$now+3*$d,'grade'=>0]);
$w=addmod('workshop',$c,['name'=>'CAL_WORKSHOP','submissionstart'=>$now+1*$d,'submissionend'=>$now+2*$d,'assessmentstart'=>$now+3*$d,'assessmentend'=>$now+4*$d]);
$pg=addmod('page',$c,['name'=>'CAL_PAGE','content'=>'x','completion'=>2,'completionview'=>1]);
end_();
dump("select id,name,eventtype,modulename,instance,courseid,userid,groupid,timestart,timeduration,priority,component,type from {event} where courseid=? order by id",[$c->id]);
// ---------- completion
$cm=get_coursemodule_from_id('page',$pg->cmid); $course=$DB->get_record('course',['id'=>$c->id]);
begin('X1 s1 "ve" la página (completion->set_module_viewed, lo que hace page/view.php)');
as_user($s1); $comp=new completion_info($course); $comp->set_module_viewed($cm,$s1->id); end_();
dump("select id,coursemoduleid,userid,timecreated from {course_modules_viewed} where coursemoduleid=?",[$pg->cmid]);
dump("select id,coursemoduleid,userid,completionstate,overrideby,timemodified from {course_modules_completion} where coursemoduleid=?",[$pg->cmid]);
// criterio de curso: completar page + assign (actividad) ; agregación all
as_admin();
begin('X2 configurar finalización de curso (criterio de actividades: page+assign, agregación ALL)');
$data=new stdClass; $data->id=$c->id; $data->criteria_activity=[$pg->cmid=>1,$a->cmid=>1]; $data->activity_aggregation=COMPLETION_AGGREGATION_ALL; $data->overall_aggregation=COMPLETION_AGGREGATION_ALL;
$crit=completion_criteria::factory(['criteriatype'=>COMPLETION_CRITERIA_TYPE_ACTIVITY]); $crit->update_config($data);
$aggr=new completion_aggregation(['course'=>$c->id,'criteriatype'=>COMPLETION_CRITERIA_TYPE_ACTIVITY]); $aggr->setMethod(COMPLETION_AGGREGATION_ALL); $aggr->save();
$DB->execute("update {course} set enablecompletion=1 where id=?",[$c->id]);
end_();
dump("select id,course,criteriatype,module,moduleinstance from {course_completion_criteria} where course=?",[$c->id]);
dump("select * from {course_completion_aggr_methd} where course=?",[$c->id]);
// assign: entregar, calificar
$cma=get_coursemodule_from_id('assign',$a->cmid); $ctxa=context_module::instance($cma->id);
as_user($s1); $asg=new assign($ctxa,$cma,$course);
begin('X3a s1 guarda borrador (generator deja submissiondrafts=1): completionsubmit NO se cumple con status=draft');
$dd=new stdClass; $dd->userid=$s1->id; $dd->id=$cma->id; $dd->onlinetext_editor=['text'=>'<p>hi</p>','format'=>1,'itemid'=>file_get_unused_draft_itemid()]; $n=[]; $asg->save_submission($dd,$n); end_();
dump("select id,status from {assign_submission} where assignment=?",[$a->id]);
dump("select coursemoduleid,userid,completionstate from {course_modules_completion} where userid=? and coursemoduleid=?",[$s1->id,$cma->id]);
begin('X3b s1 pulsa Enviar (submit_for_grading) -> status=submitted');
$d2=new stdClass; $d2->userid=$s1->id; $ok=$asg->submit_for_grading($d2,$n); o("submit_for_grading=".var_export($ok,1)." ".json_encode($n)."\n"); end_();
dump("select id,status from {assign_submission} where assignment=?",[$a->id]);
dump("select coursemoduleid,userid,completionstate from {course_modules_completion} where userid=? and coursemoduleid=?",[$s1->id,$cma->id]);
as_user($t); $asg=new assign($ctxa,$cma,$course);
begin('X4 docente califica la tarea (completionusegrade)');
$g=new stdClass; $g->grade=75; $g->attemptnumber=-1; $g->addattempt=0; $g->sendstudentnotifications=0; $g->applytoall=1; $asg->save_grade($s1->id,$g); end_();
dump("select coursemoduleid,userid,completionstate,timemodified from {course_modules_completion} where userid=? and coursemoduleid=? order by coursemoduleid",[$s1->id,$cma->id]);
dump("select * from {course_completions} where course=?",[$c->id]);
dump("select * from {course_completion_crit_compl} where course=?",[$c->id]);
as_user($s1); begin('X5 s1 ve la tarea (falta la regla completionview) -> completa; se marca course_completions como pendiente de agregar');
$comp=new completion_info($course); $comp->set_module_viewed($cma,$s1->id); end_();
dump("select coursemoduleid,userid,completionstate,timemodified from {course_modules_completion} where userid=? and coursemoduleid in (?,?)",[$s1->id,$cma->id,$pg->cmid]);
dump("select id,course,userid,timeenrolled,timestarted,timecompleted,reaggregate from {course_completions} where course=?",[$c->id]);
dump("select id,course,userid,criteriaid,timecompleted from {course_completion_crit_compl} where course=?",[$c->id]);
file_put_contents(__DIR__.'/out/comp_ids.json',json_encode(['course'=>$c->id,'cma'=>$cma->id,'pg'=>$pg->cmid]));
o("\n(la agregación de curso la hace la cron: completion_regular_task)\n");
