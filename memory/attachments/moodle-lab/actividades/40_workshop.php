<?php
require __DIR__.'/lib.php';
require_once($CFG->dirroot.'/mod/workshop/locallib.php'); require_once($CFG->dirroot.'/mod/workshop/classes/external.php');
$c=act_setup('LIVE_act_workshop'); $t=act_user('act_teacher'); $S=[act_user('act_s1'),act_user('act_s2'),act_user('act_s3'),act_user('act_s4')];
begin('W1 crear taller (strategy=accumulative, eval=best, nota envío 80 + nota evaluación 20)');
$w=addmod('workshop',$c,['name'=>'TALLER_ACT','strategy'=>'accumulative','evaluation'=>'best','grade'=>80,'gradinggrade'=>20,'submissiontypetext'=>1,'submissiontypefile'=>0,'numexamples'=>0,'examplesmode'=>0,'nattachments'=>0,'useselfassessment'=>0,'useexamples'=>0,'usepeerassessment'=>1]);
end_();
dump("select id,name,phase,strategy,evaluation,grade,gradinggrade,examplesmode,useexamples,usepeerassessment,useselfassessment,latesubmissions,phaseswitchassessment from {workshop} where id=?",[$w->id]);
dump("select id,workshopid,comparison from {workshopeval_best_settings} where workshopid=?",[$w->id]);
dump("select id,itemname,itemnumber,grademax from {grade_items} where itemmodule='workshop' and iteminstance=?",[$w->id]);
// dimensiones (equivalente al formulario "Edit assessment form")
begin('W2 definir formulario de evaluación (2 dimensiones accumulative, vía DB como lo haría save_edit_strategy_form)');
foreach([['Claridad',10,1],['Contenido',10,2]] as $i=>$d){ $DB->insert_record('workshopform_accumulative',(object)['workshopid'=>$w->id,'sort'=>$i+1,'description'=>$d[0],'descriptionformat'=>FORMAT_HTML,'grade'=>$d[1],'weight'=>$d[2]]); }
end_();
$cm=get_coursemodule_from_id('workshop',$w->cmid); $course=$c;
$W=function() use($cm,$c,$DB){ return new workshop($DB->get_record('workshop',['id'=>$cm->instance]),$cm,$c); };
$ph=function($p,$label) use($W,$DB){ as_user($DB->get_record('user',['username'=>'act_teacher'])); begin($label); $W()->switch_phase($p); end_(); };
$ph(workshop::PHASE_SUBMISSION,'W3 fase setup -> submission (switch_phase 20)');
dump("select id,phase,phaseswitchassessment from {workshop} where id=?",[$w->id]);
// envíos
$sub=[];
foreach($S as $i=>$u){ as_user($u); begin("W4.$i {$u->username} envía su trabajo (mod_workshop_external::add_submission)"); $r=\mod_workshop_external::add_submission($w->id,"Trabajo de {$u->username}","<p>contenido {$u->username}</p>",FORMAT_HTML); $sub[$u->id]=$r['submissionid']; end_(); }
dump("select id,workshopid,authorid,title,grade,gradeover,published,late,feedbackauthor,timecreated from {workshop_submissions} where workshopid=? order by id",[$w->id]);
$ph(workshop::PHASE_ASSESSMENT,'W5 submission -> assessment (20 -> 30)');
// asignación manual: cada uno evalúa a los otros 2
as_user($t); begin('W6 asignación de pares (add_allocation: cada uno de 4 evalúa a los otros 3 -> 12 asignaciones)');
$wk=$W(); $ids=array_keys($sub);
foreach($ids as $rev){ foreach($ids as $au){ if($rev!=$au){ $wk->add_allocation($DB->get_record('workshop_submissions',['id'=>$sub[$au]]),$rev,1); } } }
end_();
dump("select id,submissionid,reviewerid,weight,grade,gradinggrade,gradinggradeover,timecreated from {workshop_assessments} order by id");
// s1 da 10,10; s2 9,10; s3 10,9; s4 2,3 (outlier)
$dims=array_values($DB->get_records('workshopform_accumulative',['workshopid'=>$w->id],'sort')); 
$gr=[ $S[0]->id=>[10,10], $S[1]->id=>[9,10], $S[2]->id=>[10,9], $S[3]->id=>[2,3] ];
foreach($S as $u){ as_user($u); $as=$DB->get_records_sql("select a.* from {workshop_assessments} a join {workshop_submissions} s on s.id=a.submissionid where a.reviewerid=? and s.workshopid=? order by a.id",[$u->id,$w->id]);
 foreach($as as $a){ begin("W7 {$u->username} evalúa la entrega {$a->submissionid} (update_assessment)");
  $data=[['name'=>'nodims','value'=>2],['name'=>'feedbackauthor','value'=>'<p>ok</p>'],['name'=>'feedbackauthorformat','value'=>1],['name'=>'feedbackauthorinlineattachmentsid','value'=>0],['name'=>'feedbackauthorattachmentsid','value'=>0]];
  foreach($dims as $k=>$d){ $data[]=['name'=>"gradeid__idx_$k",'value'=>0]; $data[]=['name'=>"dimensionid__idx_$k",'value'=>$d->id]; $data[]=['name'=>"grade__idx_$k",'value'=>$gr[$u->id][$k]]; $data[]=['name'=>"peercomment__idx_$k",'value'=>"c$k"]; $data[]=['name'=>"peercommentformat__idx_$k",'value'=>1]; }
  $data[]=['name'=>'weight','value'=>1];
  $r=\mod_workshop_external::update_assessment($a->id,$data); o("  update_assessment -> ".json_encode($r)."\n"); end_(); } }
dump("select id,submissionid,reviewerid,grade,gradinggrade,feedbackauthor from {workshop_assessments} order by id");
dump("select id,assessmentid,dimensionid,grade,peercomment from {workshop_grades} order by id limit 12");
$ph(workshop::PHASE_EVALUATION,'W8 assessment -> evaluation (30 -> 40)');
dump("select id,submissionid,reviewerid,grade,gradinggrade from {workshop_assessments} order by id");
// evaluación best
as_user($t); begin('W9 recalcular: aggregate_submission_grades + evaluación "best" + aggregate_grading_grades');
$wk=$W(); $wk->aggregate_submission_grades(); $ev=$wk->grading_evaluation_instance(); $ev->update_grading_grades((object)['comparison'=>5]); $wk->aggregate_grading_grades();
end_();
dump("select id,authorid,grade,gradeover from {workshop_submissions} where workshopid=? order by id",[$w->id]);
dump("select id,submissionid,reviewerid,grade,gradinggrade from {workshop_assessments} order by id");
dump("select id,workshopid,userid,gradinggrade from {workshop_aggregations} where workshopid=? order by userid",[$w->id]);
dump("select userid,itemid,finalgrade,rawgrade from {grade_grades} where itemid in (select id from {grade_items} where itemmodule='workshop' and iteminstance=?) order by itemid,userid",[$w->id]);
$ph(workshop::PHASE_CLOSED,'W10 evaluation -> closed (40 -> 50): empuja notas al libro');
dump("select userid,itemid,finalgrade,rawgrade from {grade_grades} where itemid in (select id from {grade_items} where itemmodule='workshop' and iteminstance=?) order by itemid,userid",[$w->id]);
dump("select id,itemname,itemnumber,grademax from {grade_items} where itemmodule='workshop' and iteminstance=?",[$w->id]);
dump("select id,phase from {workshop} where id=?",[$w->id]);
file_put_contents(__DIR__.'/out/ws_ids.json',json_encode(['cmid'=>$w->cmid]));
