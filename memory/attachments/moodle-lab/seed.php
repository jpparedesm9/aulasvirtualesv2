<?php
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/user/lib.php'); require_once($CFG->dirroot.'/lib/enrollib.php'); require_once($CFG->dirroot.'/mod/quiz/locallib.php');
\core\session\manager::set_user(get_admin());
$N=(int)($argv[1]??2000); $E=(int)($argv[2]??1500);
$t=microtime(true); $ep=enrol_get_plugin('manual'); $inst=$DB->get_record('enrol',['courseid'=>2,'enrol'=>'manual']);
$sid=$DB->get_field('role','id',['shortname'=>'student']); $pwd=hash_internal_user_password('Pass1234!x');
for($i=1;$i<=$N;$i++){ $u="load$i"; if($DB->record_exists('user',['username'=>$u])) continue;
  $id=user_create_user((object)['username'=>$u,'password'=>'Pass1234!x','firstname'=>"Load",'lastname'=>"User$i",'email'=>"$u@example.com",'auth'=>'manual','confirmed'=>1,'mnethostid'=>$CFG->mnet_localhost_id,'lang'=>'en'],false,false);
  if($i<=$E) $ep->enrol_user($inst,$id,$sid);
  if($i%250==0) echo "$i ".round(microtime(true)-$t,1)."s\n"; }
// ampliar quiz a 10 preguntas
$cm=get_coursemodule_from_id('quiz',6,0,false,MUST_EXIST); $quiz=$DB->get_record('quiz',['id'=>$cm->instance]); $ctx=context_module::instance($cm->id);
$top=question_get_top_category($ctx->id,true); $cat=$DB->get_record('question_categories',['id'=>$top->id]);
for($k=1;$k<=8;$k++){ $q=new stdClass;$q->category=$cat->id.','.$cat->contextid;$q->qtype='truefalse';$q->createdby=2;$q->modifiedby=2;
 $f=new stdClass;$f->category=$q->category;$f->name="TF $k";$f->questiontext=['text'=>"<p>Afirmación $k</p>",'format'=>FORMAT_HTML];$f->defaultmark=1;$f->penalty=0.33;$f->generalfeedback=['text'=>'','format'=>FORMAT_HTML];$f->correctanswer=$k%2;$f->feedbacktrue=['text'=>'','format'=>FORMAT_HTML];$f->feedbackfalse=['text'=>'','format'=>FORMAT_HTML];$f->status='ready';$f->context=context::instance_by_id($cat->contextid);
 $q->name=$f->name;$q->questiontext=$f->questiontext['text'];$q->questiontextformat=FORMAT_HTML;$q->generalfeedback='';$q->generalfeedbackformat=FORMAT_HTML;$q->defaultmark=1;$q->penalty=0.33;$q->parent=0;$q->stamp=make_unique_id_code();
 $r=question_bank::get_qtype('truefalse')->save_question($q,$f); quiz_add_quiz_question($r->id,$quiz,0,1+(int)($k/4)); }
\mod_quiz\grade_calculator::create($quiz = quiz_settings::create($cm->instance))->recompute_quiz_sumgrades();
echo "done ".round(microtime(true)-$t,1)."s users=".$DB->count_records('user')." enrolled=".$DB->count_records('user_enrolments')." slots=".$DB->count_records('quiz_slots')."\n";
