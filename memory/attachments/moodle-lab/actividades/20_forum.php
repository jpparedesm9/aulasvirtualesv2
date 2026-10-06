<?php
require __DIR__.'/lib.php';
require_once($CFG->dirroot.'/mod/forum/lib.php');
$c=act_setup('LIVE_act_forum'); $t=act_user('act_teacher'); $s1=act_user('act_s1'); $s2=act_user('act_s2'); $s3=act_user('act_s3');
$g=gen();
// F1 crear foros
begin('F1 crear 3 foros (general forzado+ratings, qanda, eachuser)');
$fg=addmod('forum',$c,['name'=>'FORO_GENERAL','type'=>'general','forcesubscribe'=>FORUM_INITIALSUBSCRIBE,'trackingtype'=>FORUM_TRACKING_FORCED,'assessed'=>RATING_AGGREGATE_AVERAGE,'scale'=>5,'completion'=>2,'completiondiscussions'=>1,'completionreplies'=>1,'completionposts'=>0]);
$fq=addmod('forum',$c,['name'=>'FORO_QANDA','type'=>'qanda','forcesubscribe'=>FORUM_CHOOSESUBSCRIBE,'trackingtype'=>FORUM_TRACKING_OPTIONAL]);
$fe=addmod('forum',$c,['name'=>'FORO_EACHUSER','type'=>'eachuser','forcesubscribe'=>FORUM_DISALLOWSUBSCRIBE,'grade_forum'=>10]);
end_();
dump("select id,name,type,forcesubscribe,trackingtype,assessed,scale,grade_forum,maxattachments,maxbytes,blockperiod,blockafter,warnafter,lockdiscussionafter,duedate,cutoffdate from {forum} where course=? order by id",[$c->id]);
dump("select forum,userid from {forum_subscriptions} order by forum,userid");
dump("select id,itemname,itemnumber,itemtype,itemmodule,iteminstance,gradetype,grademax,scaleid from {grade_items} where courseid=? and itemmodule='forum' order by id",[$c->id]);
// F2 estudiante abre discusión en general
as_user($s1);
begin('F2 s1 crea discusión (forum_add_discussion) en FORO_GENERAL');
$d=(object)['course'=>$c->id,'forum'=>$fg->id,'name'=>'Discusión de s1','message'=>'<p>Hola foro</p>','messageformat'=>FORMAT_HTML,'messagetrust'=>0,'discussionsubscribe'=>true,'mailnow'=>0,'userid'=>$s1->id,'groupid'=>-1,'timestart'=>0,'timeend'=>0,'attachments'=>0];
$cmg=get_coursemodule_from_instance('forum',$fg->id); $d->itemid=0; $msg=''; $did=forum_add_discussion($d,null,$msg,$s1->id); o("discussion id=$did\n");
end_();
dump("select id,forum,name,firstpost,userid,groupid,timemodified,usermodified,timestart,timeend,pinned,timelocked from {forum_discussions} where id=?",[$did]);
dump("select id,discussion,parent,userid,subject,mailed,mailnow,deleted,privatereplyto,wordcount,charcount,created,modified from {forum_posts} where discussion=?",[$did]);
dump("select * from {forum_queue} where discussionid=?",[$did]);
dump("select id,forum,discussion,userid,preference from {forum_discussion_subs} where forum=?",[$fg->id]);
dump("select count(*) n from {forum_read}");
// F3 respuestas de s2 y s3
as_user($s2); begin('F3 s2 responde (forum_add_new_post)');
$first=$DB->get_record('forum_posts',['discussion'=>$did,'parent'=>0]);
$p=(object)['discussion'=>$did,'parent'=>$first->id,'userid'=>$s2->id,'created'=>time(),'modified'=>time(),'mailed'=>0,'subject'=>'Re: Discusión de s1','message'=>'<p>Respuesta de s2</p>','messageformat'=>FORMAT_HTML,'messagetrust'=>0,'attachment'=>'','totalscore'=>0,'mailnow'=>0,'forum'=>$fg->id,'course'=>$c->id,'itemid'=>0];
$pid=forum_add_new_post($p,null,$msg); o("reply id=$pid\n"); end_();
dump("select id,discussion,parent,userid,mailed,mailnow from {forum_posts} where discussion=? order by id",[$did]);
dump("select id,userid,usermodified,timemodified from {forum_discussions} where id=?",[$did]);
$DB->set_field('user','trackforums',1,['id'=>$s3->id]); $s3=$DB->get_record('user',['id'=>$s3->id]); o('s3.trackforums puesto a 1 (default 0)\n');
// lectura
begin('F4 s2 lee la discusión (forum_tp_mark_post_read) -> forum_read');
foreach($DB->get_records('forum_posts',['discussion'=>$did]) as $po){ forum_tp_mark_post_read($s2->id,$po); }
end_();
dump("select id,userid,forumid,discussionid,postid,firstread,lastread from {forum_read} order by id");
as_user($s3); $un3=forum_tp_count_forum_unread_posts($cmg,$c,true); as_user($s2); $un2=forum_tp_count_forum_unread_posts($cmg,$c,true); o("
forum_tp_count_forum_unread_posts: s3 (no leyó)=$un3 ; s2 (leyó)=$un2
");
// ratings
as_user($t); begin('F5 docente califica (rating=4) el post de s2 (core_rating_external::add_rating)');
$ctxg=context_module::instance($cmg->id);
$r=\core_rating_external::add_rating('module',$cmg->id,'mod_forum','post',$pid,5,4,$s2->id,RATING_AGGREGATE_AVERAGE);
o("resultado: ".json_encode($r)."\n"); end_();
dump("select id,component,ratingarea,itemid,scaleid,rating,userid,contextid from {rating}");
dump("select id,itemid,userid,rawgrade,finalgrade,rawgrademax from {grade_grades} where itemid in (select id from {grade_items} where itemmodule='forum' and iteminstance=?)",[$fg->id]);
dump("select id,itemname,itemnumber,gradetype,grademax,scaleid from {grade_items} where itemmodule='forum' and iteminstance=?",[$fg->id]);
// Q&A
as_user($s1); $cmq=get_coursemodule_from_instance('forum',$fq->id);
begin('Q1 qanda: s1 pregunta; s3 intenta ver respuestas');
$d=(object)['course'=>$c->id,'forum'=>$fq->id,'name'=>'Pregunta s1','message'=>'<p>¿Cómo?</p>','messageformat'=>FORMAT_HTML,'messagetrust'=>0,'mailnow'=>1,'userid'=>$s1->id,'groupid'=>-1,'timestart'=>0,'timeend'=>0,'itemid'=>0];
$qd=forum_add_discussion($d,null,$msg,$s1->id); end_();
$q1=$DB->get_record('forum_posts',['discussion'=>$qd,'parent'=>0]);
as_user($t); $rp=(object)['discussion'=>$qd,'parent'=>$q1->id,'userid'=>$t->id,'created'=>time(),'modified'=>time(),'mailed'=>0,'subject'=>'Re','message'=>'<p>Respuesta docente</p>','messageformat'=>FORMAT_HTML,'messagetrust'=>0,'attachment'=>'','totalscore'=>0,'mailnow'=>0,'forum'=>$fq->id,'course'=>$c->id,'itemid'=>0];
$tp=forum_add_new_post($rp,null,$msg);
$forumo=$DB->get_record('forum',['id'=>$fq->id]); $discr=$DB->get_record('forum_discussions',['id'=>$qd]); $postr=$DB->get_record('forum_posts',['id'=>$tp]);
foreach([$s3,$s1] as $u){ as_user($u); $vf=mod_forum\local\container::get_vault_factory(); 
 $ent=\mod_forum\local\container::get_entity_factory(); }
// visibilidad con la capa legacy
foreach([$s3,$s2,$s1] as $u){ as_user($u); o("qanda: usuario {$u->username} ve la respuesta del docente? ".var_export(forum_user_can_see_post($forumo,$discr,$postr,$u,$cmq,false),1)."\n"); }
as_user($s3); $rp2=(object)['discussion'=>$qd,'parent'=>$q1->id,'userid'=>$s3->id,'created'=>time(),'modified'=>time(),'mailed'=>0,'subject'=>'Re','message'=>'<p>Mi propia respuesta</p>','messageformat'=>FORMAT_HTML,'messagetrust'=>0,'attachment'=>'','totalscore'=>0,'mailnow'=>0,'forum'=>$fq->id,'course'=>$c->id,'itemid'=>0];
forum_add_new_post($rp2,null,$msg);
o("qanda: tras responder s3 ve la respuesta del docente? ".var_export(forum_user_can_see_post($forumo,$discr,$postr,$s3,$cmq,false),1)."\n");
$DB->set_field('forum_posts','created',time()-3600,['discussion'=>$qd,'userid'=>$s3->id]); $DB->set_field('forum_posts','modified',time()-3600,['discussion'=>$qd,'userid'=>$s3->id]);
o("qanda: con post de s3 antiguo (>maxeditingtime=".$CFG->maxeditingtime."s) s3 ve la respuesta del docente? ".var_export(forum_user_can_see_post($forumo,$discr,$postr,$s3,$cmq,false),1)."\n");
// suscripción opcional
as_user($s2); begin('S1 s2 se suscribe al FORO_QANDA (forum_subscribe) y a una discusión');
\mod_forum\subscriptions::subscribe_user($s2->id,$forumo,context_module::instance($cmq->id));
\mod_forum\subscriptions::subscribe_user_to_discussion($s2->id,$discr,context_module::instance($cmq->id)); end_();
dump("select forum,userid from {forum_subscriptions} where forum=?",[$fq->id]);
dump("select forum,discussion,userid,preference from {forum_discussion_subs} where forum=?",[$fq->id]);
// eachuser
$cme=get_coursemodule_from_instance('forum',$fe->id); $fo=$DB->get_record('forum',['id'=>$fe->id]);
as_user($s1); $d=(object)['course'=>$c->id,'forum'=>$fe->id,'name'=>'Mi única discusión','message'=>'<p>x</p>','messageformat'=>FORMAT_HTML,'messagetrust'=>0,'mailnow'=>0,'userid'=>$s1->id,'groupid'=>-1,'timestart'=>0,'timeend'=>0,'itemid'=>0];
forum_add_discussion($d,null,$msg,$s1->id);
o("\neachuser: s1 puede abrir 2ª discusión? ".var_export(forum_user_can_post_discussion($fo,-1,-1,$cme,context_module::instance($cme->id)),1)."; s2 (no ha posteado)? ");
as_user($s2); o(var_export(forum_user_can_post_discussion($fo,-1,-1,$cme,context_module::instance($cme->id)),1)."\n");
// digest
begin('D1 s3 pone digest completo (forum_set_user_maildigest) y s2 digest breve');
forum_set_user_maildigest($fg? $DB->get_record('forum',['id'=>$fg->id]):null,1,$s3);
end_();
dump("select userid,forum,maildigest from {forum_digests}");
dump("select id,username,maildigest,autosubscribe,trackforums from {user} where username like 'act_%'");
o("\n--- estado de cola antes del cron ---\n");
dump("select id,discussion,userid,mailed,mailnow,created from {forum_posts} p where discussion in (select id from {forum_discussions} where course=?) order by id",[$c->id]);
dump("select classname,count(*) c from {task_adhoc} group by 1");
file_put_contents(__DIR__.'/out/forum_ids.json',json_encode(['course'=>$c->id,'fg'=>$fg->id,'did'=>$did]));
