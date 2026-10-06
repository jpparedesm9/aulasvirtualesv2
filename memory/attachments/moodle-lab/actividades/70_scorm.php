<?php
require __DIR__.'/lib.php';
require_once($CFG->dirroot.'/mod/scorm/locallib.php');
$c=act_setup('LIVE_act_scorm'); $t=act_user('act_teacher'); $s1=act_user('act_s1'); $s2=act_user('act_s2');
as_admin();
begin('M1 subir paquete SCORM 1.2 mínimo (draft -> mod_scorm "package") y crear actividad');
$draft=file_get_unused_draft_itemid(); get_file_storage()->create_file_from_pathname(['component'=>'user','filearea'=>'draft','contextid'=>context_user::instance($USER->id)->id,'itemid'=>$draft,'filename'=>'act.zip','filepath'=>'/','userid'=>$USER->id],__DIR__.'/act.zip');
$sc=addmod('scorm',$c,['name'=>'SCORM_ACT','packagefile'=>$draft,'grademethod'=>GRADEHIGHEST,'maxgrade'=>100,'maxattempt'=>0,'whatgrade'=>HIGHESTATTEMPT,'auto'=>0,'completion'=>2,'completionstatusrequired'=>6,'completionscorerequired'=>70,'forcecompleted'=>0,'displayattemptstatus'=>1]);
end_();
dump("select id,name,scormtype,reference,version,maxgrade,grademethod,whatgrade,maxattempt,sha1hash,md5hash,revision,launch,completionstatusrequired,completionscorerequired from {scorm} where id=?",[$sc->id]);
dump("select id,scorm,manifest,organization,parent,identifier,launch,scormtype,title,sortorder from {scorm_scoes} where scorm=?",[$sc->id]);
dump("select id,scoid,name,value from {scorm_scoes_data} where scoid in (select id from {scorm_scoes} where scorm=?)",[$sc->id]);
dump("select id,component,filearea,itemid,filepath,filename,filesize from {files} where contextid=? and filename<>'.' order by id",[context_module::instance($sc->cmid)->id]);
dump("select id,itemname,itemmodule,grademax from {grade_items} where itemmodule='scorm' and iteminstance=?",[$sc->id]);
$sco=$DB->get_record('scorm_scoes',['scorm'=>$sc->id,'scormtype'=>'sco']);
// Simular lo que hace datamodel.php (scorm_insert_track)
as_user($s1);
begin('M2 s1 intento 1 vía scorm_insert_track (lo que invoca datamodel.php por cada LMSCommit)');
$att=scorm_get_last_attempt($sc->id,$s1->id); o("último intento previo=$att\n"); $att=1;
foreach([['x.start.time',time()],['cmi.core.lesson_status','incomplete'],['cmi.core.lesson_location','page2'],['cmi.suspend_data','estado=ok'],['cmi.core.score.raw','85'],['cmi.core.score.max','100'],['cmi.core.score.min','0'],['cmi.core.session_time','00:01:30'],['cmi.core.lesson_status','passed'],['cmi.core.total_time','00:01:30']] as $kv){
  scorm_insert_track($s1->id,$sc->id,$sco->id,$att,$kv[0],$kv[1]); }
end_();
dump("select id,userid,scormid,attempt from {scorm_attempt} where scormid=?",[$sc->id]);
dump("select id,scoid,attemptid,elementid,value,timemodified from {scorm_scoes_value} where attemptid in (select id from {scorm_attempt} where scormid=?) order by id",[$sc->id]);
dump("select id,element from {scorm_element} order by id");
dump("select userid,itemid,finalgrade from {grade_grades} where itemid in (select id from {grade_items} where itemmodule='scorm' and iteminstance=?)",[$sc->id]);
dump("select userid,completionstate from {course_modules_completion} where coursemoduleid=?",[$sc->cmid]);
o("\nscorm_grade_user(s1) = ".scorm_grade_user($DB->get_record('scorm',['id'=>$sc->id]),$s1->id)."\n");
begin('M3 s1 intento 2 con nota 40 (whatgrade=highest -> sigue 85)');
foreach([['cmi.core.lesson_status','failed'],['cmi.core.score.raw','40'],['cmi.core.session_time','00:00:10']] as $kv){ scorm_insert_track($s1->id,$sc->id,$sco->id,2,$kv[0],$kv[1]); }
end_();
dump("select userid,attempt,id from {scorm_attempt} where scormid=? order by id",[$sc->id]);
dump("select userid,finalgrade from {grade_grades} where itemid in (select id from {grade_items} where itemmodule='scorm' and iteminstance=?)",[$sc->id]);
file_put_contents(__DIR__.'/out/scorm_ids.json',json_encode(['cmid'=>$sc->cmid,'id'=>$sc->id,'scoid'=>$sco->id,'course'=>$c->id]));
