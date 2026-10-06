<?php
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/question/editlib.php'); require_once($CFG->dirroot.'/mod/quiz/locallib.php');
$cm = get_coursemodule_from_id('quiz', 6, 0, false, MUST_EXIST); $quiz=$DB->get_record('quiz',['id'=>$cm->instance]);
$ctx = context_module::instance($cm->id);
$top = question_get_top_category($ctx->id, true);
$cat = $DB->get_record('question_categories',['id'=>$top->id]);
echo "top cat {$cat->id} ctx {$cat->contextid} name {$cat->name}\n";
$mk=function($type,$name,$text,$extra) use ($cat){ $q=new stdClass; $q->category=$cat->id.','.$cat->contextid; $q->qtype=$type; $q->createdby=2;$q->modifiedby=2;
 $f=new stdClass; $f->category=$q->category; $f->name=$name; $f->questiontext=['text'=>"<p>$text</p>",'format'=>FORMAT_HTML]; $f->defaultmark=1; $f->penalty=0.3333333; $f->generalfeedback=['text'=>'','format'=>FORMAT_HTML]; $f->status=\core_question\local\bank\question_version_status::QUESTION_STATUS_READY;
 foreach($extra as $k=>$v)$f->$k=$v; $f->context=context::instance_by_id($cat->contextid);
 $q->name=$name; $q->questiontext=$f->questiontext['text']; $q->questiontextformat=FORMAT_HTML;$q->generalfeedback='';$q->generalfeedbackformat=FORMAT_HTML;$q->defaultmark=1;$q->penalty=0.3333333;$q->parent=0;$q->stamp=make_unique_id_code();
 return question_bank::get_qtype($type)->save_question($q,$f);};
$a=$mk('truefalse','Verdadero/Falso 1','Moodle es software libre.',['correctanswer'=>1,'feedbacktrue'=>['text'=>'Correcto','format'=>FORMAT_HTML],'feedbackfalse'=>['text'=>'No','format'=>FORMAT_HTML]]);
$b=$mk('multichoice','Opción múltiple 1','¿Qué lenguaje usa Moodle?',['single'=>1,'shuffleanswers'=>1,'answernumbering'=>'abc','showstandardinstruction'=>0,
 'answer'=>[['text'=>'PHP','format'=>FORMAT_HTML],['text'=>'Java','format'=>FORMAT_HTML],['text'=>'Go','format'=>FORMAT_HTML]],'fraction'=>[1.0,0.0,0.0],'feedback'=>[['text'=>'','format'=>FORMAT_HTML],['text'=>'','format'=>FORMAT_HTML],['text'=>'','format'=>FORMAT_HTML]],
 'correctfeedback'=>['text'=>'','format'=>FORMAT_HTML],'partiallycorrectfeedback'=>['text'=>'','format'=>FORMAT_HTML],'incorrectfeedback'=>['text'=>'','format'=>FORMAT_HTML]]);
foreach([$a,$b] as $q){ quiz_add_quiz_question($q->id,$quiz,0,1); }
quiz_update_sumgrades($quiz); echo "added\n";
