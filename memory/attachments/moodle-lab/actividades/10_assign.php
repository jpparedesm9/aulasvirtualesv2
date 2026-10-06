<?php
require __DIR__.'/lib.php';
require_once($CFG->dirroot.'/mod/assign/locallib.php');
$c=act_setup('LIVE_act_assign'); $t=act_user('act_teacher'); $s1=act_user('act_s1'); $s2=act_user('act_s2');
function draft_text($u,$name,$content){ $draftid=file_get_unused_draft_itemid(); $fs=get_file_storage(); $uc=context_user::instance($u->id);
 $fs->create_file_from_string(['contextid'=>$uc->id,'component'=>'user','filearea'=>'draft','itemid'=>$draftid,'filepath'=>'/','filename'=>$name,'userid'=>$u->id],$content); return $draftid; }
// ---- A1 crear
begin('A1 crear tarea (texto+archivo, borradores, workflow, 3 intentos, comentarios)');
$a=addmod('assign',$c,['name'=>'TAREA_ACT1','assignsubmission_onlinetext_enabled'=>1,'assignsubmission_file_enabled'=>1,'assignsubmission_file_maxfiles'=>2,'assignsubmission_file_maxsizebytes'=>0,
 'assignfeedback_comments_enabled'=>1,'assignfeedback_file_enabled'=>1,'submissiondrafts'=>1,'requiresubmissionstatement'=>0,'markingworkflow'=>1,'markingallocation'=>0,
 'attemptreopenmethod'=>'manual','maxattempts'=>3,'duedate'=>time()+86400*3,'allowsubmissionsfromdate'=>time()-3600,'cutoffdate'=>time()+86400*5,'gradingduedate'=>time()+86400*7,'grade'=>100,
 'completion'=>2,'completionview'=>1,'completionusegrade'=>1,'completionsubmit'=>1]);
end_();
o("cmid={$a->cmid} id={$a->id}\n");
$cm=get_coursemodule_from_id('assign',$a->cmid); $ctx=context_module::instance($cm->id);
dump("select id,name,duedate,allowsubmissionsfromdate,cutoffdate,gradingduedate,submissiondrafts,markingworkflow,attemptreopenmethod,maxattempts,teamsubmission,grade from {assign} where id=?",[$a->id]);
dump("select plugin,subtype,name,value from {assign_plugin_config} where assignment=? order by subtype,plugin,name",[$a->id]);
// ---- A2 estudiante: guardar borrador
as_user($s1); $asg=new assign($ctx,$cm,$c);
begin('A2 estudiante guarda borrador (texto + archivo)');
$d=new stdClass; $d->userid=$s1->id; $d->id=$cm->id; $d->onlinetext_editor=['text'=>'<p>Mi respuesta v1</p>','format'=>FORMAT_HTML,'itemid'=>file_get_unused_draft_itemid()]; $d->files_filemanager=draft_text($s1,'respuesta.txt','hola archivo v1');
$n=[]; $ok=$asg->save_submission($d,$n); o("save_submission=".var_export($ok,1)."\n");
end_();
dump("select id,assignment,userid,status,attemptnumber,latest,groupid,timecreated,timemodified from {assign_submission} where assignment=?",[$a->id]);
dump("select id,submission,onlinetext,onlineformat from {assignsubmission_onlinetext} ");
dump("select id,submission,numfiles from {assignsubmission_file}");
dump("select id,component,filearea,itemid,filename,filesize from {files} where contextid=? and filename<>'.'",[$ctx->id]);
dump("select id,assignment,userid,mailed,locked,extensionduedate,workflowstate,allocatedmarker from {assign_user_flags} where assignment=?",[$a->id]);
// ---- A3 enviar
begin('A3 estudiante pulsa "Enviar tarea" (borrador -> submitted)');
$d=new stdClass; $d->userid=$s1->id; $n=[]; $ok=$asg->submit_for_grading($d,$n); o("submit=".var_export($ok,1)." ".json_encode($n)."\n");
end_();
dump("select id,userid,status,attemptnumber,latest,timemodified from {assign_submission} where assignment=?",[$a->id]);
dump("select userid,completionstate,timemodified from {course_modules_completion} where coursemoduleid=?",[$cm->id]);
// ---- A4 docente califica con workflow
as_user($t); $asg=new assign($ctx,$cm,$c);
begin('A4 docente califica (nota 80 + comentario) con workflow=inmarking');
$d=new stdClass; $d->grade=80; $d->workflowstate='inmarking'; $d->attemptnumber=-1; $d->addattempt=0; $d->sendstudentnotifications=0; $d->assignfeedbackcomments_editor=['text'=>'<p>Buen trabajo, mejora la conclusión</p>','format'=>FORMAT_HTML,'itemid'=>file_get_unused_draft_itemid()];
$d->assignfeedback_file_files_filemanager=file_get_unused_draft_itemid(); $d->applytoall=1;
$asg->save_grade($s1->id,$d); end_();
dump("select id,assignment,userid,grade,attemptnumber,grader,timecreated,timemodified from {assign_grades} where assignment=?",[$a->id]);
dump("select id,grade,assignment,commenttext from {assignfeedback_comments}");
dump("select id,itemid,userid,rawgrade,finalgrade,hidden,locked,overridden,feedback from {grade_grades} where itemid in (select id from {grade_items} where itemmodule='assign' and iteminstance=?)",[$a->id]);
dump("select id,itemname,itemmodule,grademax,gradepass,hidden from {grade_items} where itemmodule='assign' and iteminstance=?",[$a->id]);
dump("select userid,workflowstate from {assign_user_flags} where assignment=?",[$a->id]);
// ---- A5 workflow: liberar
begin('A5 docente cambia workflow a "released" (nota visible al estudiante)');
$d=new stdClass; $d->grade=80; $d->workflowstate='released'; $d->attemptnumber=-1; $d->addattempt=0; $d->sendstudentnotifications=0; $d->assignfeedbackcomments_editor=['text'=>'<p>Buen trabajo, mejora la conclusión</p>','format'=>FORMAT_HTML,'itemid'=>file_get_unused_draft_itemid()]; $d->applytoall=1;
$asg->save_grade($s1->id,$d); end_();
dump("select id,itemid,userid,finalgrade,hidden from {grade_grades} where itemid in (select id from {grade_items} where itemmodule='assign' and iteminstance=?)",[$a->id]);
dump("select userid,workflowstate from {assign_user_flags} where assignment=?",[$a->id]);
// ---- A6 nuevo intento
begin('A6 docente abre nuevo intento (reopen manual) para s1');
$asg->save_grade($s1->id,(function() use($s1){$d=new stdClass;$d->grade=80;$d->workflowstate='released';$d->attemptnumber=-1;$d->addattempt=1;$d->sendstudentnotifications=0;$d->assignfeedbackcomments_editor=['text'=>'<p>OK</p>','format'=>FORMAT_HTML,'itemid'=>file_get_unused_draft_itemid()];$d->applytoall=1;return $d;})());
end_();
dump("select id,userid,status,attemptnumber,latest from {assign_submission} where assignment=? order by id",[$a->id]);
// s1 intento 2
as_user($s1); $asg=new assign($ctx,$cm,$c);
begin('A7 estudiante envía intento 2');
$d=new stdClass; $d->userid=$s1->id; $d->id=$cm->id; $d->onlinetext_editor=['text'=>'<p>Intento 2</p>','format'=>FORMAT_HTML,'itemid'=>file_get_unused_draft_itemid()]; $d->files_filemanager=draft_text($s1,'v2.txt','v2');
$n=[]; $asg->save_submission($d,$n); $d2=new stdClass; $d2->userid=$s1->id; $asg->submit_for_grading($d2,$n); end_();
dump("select id,userid,status,attemptnumber,latest from {assign_submission} where assignment=? order by id",[$a->id]);
dump("select id,submission,substr(onlinetext,1,30) t from {assignsubmission_onlinetext}");
// ---- extensión y fecha límite, s2 envía tarde
as_user($t); $asg=new assign($ctx,$cm,$c);
begin('A8 docente concede extensión a s2 (save_user_extension)');
$asg->save_user_extension($s2->id,time()+86400*10); end_();
dump("select userid,extensionduedate from {assign_user_flags} where assignment=?",[$a->id]);
// fecha límite pasada: cambiar duedate y cutoff para probar bloqueo
$DB->set_field('assign','cutoffdate',time()-100,['id'=>$a->id]); $DB->set_field('assign','duedate',time()-3600,['id'=>$a->id]);
as_user($s2); $asg=new assign($ctx,$cm,$c); 
o("\nDespués de cutoff pasado: s2 (con extensión) puede editar? ".var_export($asg->submissions_open($s2->id),1)."; s3 puede? ".var_export((new assign($ctx,$cm,$c))->submissions_open(act_user('act_s3')->id),1)."\n");
begin('A9 s2 envía con extensión tras cutoff');
$d=new stdClass; $d->userid=$s2->id; $d->id=$cm->id; $d->onlinetext_editor=['text'=>'<p>tarde</p>','format'=>FORMAT_HTML,'itemid'=>file_get_unused_draft_itemid()]; $d->files_filemanager=file_get_unused_draft_itemid(); $n=[]; $ok=$asg->save_submission($d,$n); o("save=".var_export($ok,1)." ".json_encode($n)."\n"); end_();
// s3 sin extensión
$s3=act_user('act_s3'); as_user($s3); $asg=new assign($ctx,$cm,$c);
$d=new stdClass; $d->userid=$s3->id; $d->id=$cm->id; $d->onlinetext_editor=['text'=>'<p>muy tarde</p>','format'=>FORMAT_HTML,'itemid'=>file_get_unused_draft_itemid()]; $d->files_filemanager=file_get_unused_draft_itemid(); $n=[];
try{ $ok=$asg->save_submission($d,$n); o("s3 save=".var_export($ok,1)." ".json_encode($n)."\n"); }catch(Throwable $e){ o("s3 EXCEPCION: ".get_class($e).": ".$e->getMessage()."\n"); }
dump("select id,userid,status,attemptnumber from {assign_submission} where assignment=? and userid in (?,?) order by id",[$a->id,$s2->id,$s3->id]);
// ---- B: entrega grupal
as_admin();
begin('B1 crear grupo + tarea grupal (teamsubmission=1, requireallteammemberssubmit=0)');
$g=gen(); $grp=$g->create_group(['courseid'=>$c->id,'name'=>'ACT_G1']); groups_add_member($grp->id,$s1->id); groups_add_member($grp->id,$s2->id);
$b=addmod('assign',$c,['name'=>'TAREA_GRUPAL_ACT','teamsubmission'=>1,'requireallteammemberssubmit'=>0,'assignsubmission_onlinetext_enabled'=>1,'submissiondrafts'=>0,'duedate'=>time()+86400*2,'grade'=>100,'preventsubmissionnotingroup'=>0]);
end_();
$cmb=get_coursemodule_from_id('assign',$b->cmid); $ctxb=context_module::instance($cmb->id);
as_user($s1); $asg=new assign($ctxb,$cmb,$c);
begin('B2 s1 entrega por el grupo');
$d=new stdClass; $d->userid=$s1->id; $d->id=$cmb->id; $d->onlinetext_editor=['text'=>'<p>entrega de grupo</p>','format'=>FORMAT_HTML,'itemid'=>file_get_unused_draft_itemid()]; $n=[]; $asg->save_submission($d,$n); end_();
dump("select id,userid,groupid,status,attemptnumber,latest from {assign_submission} where assignment=? order by id",[$b->id]);
as_user($t); $asg=new assign($ctxb,$cmb,$c);
begin('B3 docente califica al grupo (applytoall=1)');
$d=new stdClass; $d->grade=70; $d->attemptnumber=-1; $d->addattempt=0; $d->sendstudentnotifications=0; $d->applytoall=1;
$asg->save_grade($s1->id,$d); end_();
dump("select id,userid,grade,attemptnumber from {assign_grades} where assignment=? order by id",[$b->id]);
dump("select userid,finalgrade from {grade_grades} where itemid in (select id from {grade_items} where itemmodule='assign' and iteminstance=?) order by userid",[$b->id]);
dump("select userid,groupid,status from {assign_submission} where assignment=? order by id",[$b->id]);
o("\nSubmisión grupal: groupid=0 es la 'default group' para usuarios sin grupo; la fila del grupo tiene userid=0.\n");
