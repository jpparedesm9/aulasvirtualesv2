<?php
// Uso: php bk_users.php <courseid> -> crea bkusr1..3 (propios del experimento), los matricula como estudiantes, y les genera datos: nota en assign, post de foro, completion, grupo.
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/user/lib.php'); require_once($CFG->dirroot.'/mod/forum/lib.php'); require_once($CFG->dirroot.'/lib/completionlib.php'); require_once($CFG->dirroot.'/group/lib.php'); require_once($CFG->dirroot.'/lib/gradelib.php');
\core\session\manager::set_user(get_admin());
$cid=(int)$argv[1]; $course=get_course($cid);
$inst=$DB->get_record('enrol',['courseid'=>$cid,'enrol'=>'manual'],'*',MUST_EXIST); $ep=enrol_get_plugin('manual'); $role=$DB->get_field('role','id',['shortname'=>'student']);
$f=$DB->get_record('forum',['course'=>$cid]); $cmf=get_coursemodule_from_instance('forum',$f->id); $pg=$DB->get_record('page',['course'=>$cid]); $cmp=get_coursemodule_from_instance('page',$pg->id);
$as=$DB->get_record('assign',['course'=>$cid]); $gi=grade_item::fetch(['courseid'=>$cid,'itemmodule'=>'assign','iteminstance'=>$as->id]);
$grp=$DB->get_record('groups',['courseid'=>$cid,'name'=>'Grupo A']);
$ci=new completion_info($course);
foreach([1,2,3] as $n){ $u="bkusr$n";
  if(!($id=$DB->get_field('user','id',['username'=>$u]))){ $id=user_create_user((object)['username'=>$u,'password'=>'Pass1234!x','firstname'=>'Bk',"lastname"=>"Usuario$n",'email'=>"$u@example.com",'auth'=>'manual','confirmed'=>1,'mnethostid'=>$CFG->mnet_localhost_id,'lang'=>'en'],true,false); }
  $ep->enrol_user($inst,$id,$role); groups_add_member($grp->id,$id);
  $gi->update_final_grade($id,50+$n*10,'bk-experiment');
  \core\session\manager::set_user(core_user::get_user($id));
  $d=new stdClass; $d->course=$cid; $d->forum=$f->id; $d->name="Hilo de bkusr$n"; $d->message="<p>mensaje $n</p>"; $d->messageformat=FORMAT_HTML; $d->messagetrust=0; $d->mailnow=0; $d->groupid=-1; $d->timestart=0;$d->timeend=0;
  $msg=''; forum_add_discussion($d,null,$msg);
  $ci->set_module_viewed($cmp,$id);
  \core\session\manager::set_user(get_admin());
  echo "$u id=$id\n";
}
