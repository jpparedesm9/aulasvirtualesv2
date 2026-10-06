<?php
require __DIR__.'/lib.php';
$c=act_setup('LIVE_act_h5p'); $s1=act_user('act_s1');
as_admin();
begin('P1 crear h5pactivity con paquete real multiple-choice-2-6.h5p (fixture del código; sin red)');
$h=addmod('h5pactivity',$c,['name'=>'H5P_ACT','packagefilepath'=>'h5p/tests/fixtures/multiple-choice-2-6.h5p','grade'=>100,'enabletracking'=>1,'grademethod'=>1,'reviewmode'=>1,'completion'=>2,'completionview'=>1,'completionpass'=>0]);
end_();
dump("select id,name,enabletracking,grademethod,reviewmode,displayoptions,grade from {h5pactivity} where id=?",[$h->id]);
dump("select id,component,filearea,filename,filesize from {files} where contextid=? and filename<>'.' ",[context_module::instance($h->cmid)->id]);
dump("select count(*) n from {h5p}"); dump("select count(*) n from {h5p_libraries}");
dump("select id,itemname,itemmodule,grademax from {grade_items} where itemmodule='h5pactivity' and iteminstance=?",[$h->id]);
$ctx=context_module::instance($h->cmid);
as_user($s1);
begin('P2 s1 envía 2 sentencias xAPI (core_xapi_statement_post: completed contenido + subcontenido)');
$mk=function($oid,$type,$raw,$max,$dur) use($s1,$CFG){ return ['actor'=>['objectType'=>'Agent','account'=>['homePage'=>$CFG->wwwroot,'name'=>(string)$s1->id]],'verb'=>['id'=>'http://adlnet.gov/expapi/verbs/completed'],
  'object'=>['objectType'=>'Activity','id'=>$oid,'definition'=>['interactionType'=>$type,'correctResponsesPattern'=>['1']]],'result'=>['completion'=>true,'success'=>$raw>=$max,'score'=>['min'=>0,'max'=>$max,'raw'=>$raw,'scaled'=>$raw/$max],'duration'=>$dur]]; };
$st=[$mk(\core_xapi\iri::generate($ctx->id,'activity'),'compound',2,2,'PT25S'), $mk(\core_xapi\iri::generate($ctx->id,'activity').'?subContentId=111-222-333','choice',1,1,'PT20S')];
try{ $r=\core_xapi\external\post_statement::execute('mod_h5pactivity',json_encode($st)); o("post_statement: ".json_encode($r)."\n"); }catch(Throwable $x){ o("EXCEPCION ".get_class($x).": ".$x->getMessage()."\n"); }
end_();
dump("select id,h5pactivityid,userid,timecreated,attempt,rawscore,maxscore,scaled,duration,completion,success from {h5pactivity_attempts} where h5pactivityid=?",[$h->id]);
dump("select id,attemptid,subcontent,interactiontype,rawscore,maxscore,duration,completion,success from {h5pactivity_attempts_results} order by id");
dump("select userid,itemid,finalgrade from {grade_grades} where itemid in (select id from {grade_items} where itemmodule='h5pactivity' and iteminstance=?)",[$h->id]);
file_put_contents(__DIR__.'/out/h5p_ids.json',json_encode(['cmid'=>$h->cmid,'id'=>$h->id,'course'=>$c->id]));
