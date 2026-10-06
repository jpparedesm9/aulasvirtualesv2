<?php
// Prepara el laboratorio API: ajustes WS, servicio externo propio, curso LIVE_ws_*, usuarios ws_*, quiz, foro y tokens.
// Uso: php -d max_input_vars=6000 setup_ws.php   (idempotente)
define('CLI_SCRIPT', true);
$M = getenv('MOODLE_DIR') ?: '/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle';
require("$M/config.php");
require_once($CFG->dirroot.'/course/lib.php'); require_once($CFG->dirroot.'/course/modlib.php');
require_once($CFG->dirroot.'/user/lib.php'); require_once($CFG->dirroot.'/lib/enrollib.php');
require_once($CFG->dirroot.'/webservice/lib.php'); require_once($CFG->dirroot.'/question/editlib.php'); require_once($CFG->dirroot.'/mod/quiz/locallib.php');
\core\session\manager::set_user(get_admin());
set_config('enablewebservices', 1); set_config('webserviceprotocols', 'rest');

// ---- curso
$course = $DB->get_record('course', ['shortname' => 'LIVE_ws_api']);
if (!$course) $course = create_course((object)['fullname'=>'LIVE_ws_api curso de pruebas API','shortname'=>'LIVE_ws_api','category'=>1,'format'=>'topics','numsections'=>3,'summary'=>'Laboratorio API','startdate'=>time(),'visible'=>1]);
echo "course {$course->id}\n";
// ---- usuarios
$mk = function($un,$fn,$ln) use ($DB,$CFG){ if($u=$DB->get_record('user',['username'=>$un])) return $u->id;
  return user_create_user((object)['username'=>$un,'password'=>'Pass1234!x','firstname'=>$fn,'lastname'=>$ln,'email'=>"$un@example.com",'auth'=>'manual','confirmed'=>1,'mnethostid'=>$CFG->mnet_localhost_id,'lang'=>'en'],true,false); };
$tid = $mk('ws_teacher','WS','Teacher'); $s1 = $mk('ws_student1','WS','Alumno1'); $s2 = $mk('ws_student2','WS','Alumno2');
$ep = enrol_get_plugin('manual'); $inst = $DB->get_record('enrol',['courseid'=>$course->id,'enrol'=>'manual']);
foreach ([[$tid,'editingteacher'],[$s1,'student']] as [$u,$r]) { $rid=$DB->get_field('role','id',['shortname'=>$r]); if(!$DB->record_exists('user_enrolments',['enrolid'=>$inst->id,'userid'=>$u])) $ep->enrol_user($inst,$u,$rid); }
echo "users $tid $s1 $s2\n";
// ---- quiz y foro
$mkmod = function($modname,$extra) use ($course,$DB){ if($DB->record_exists($modname,['course'=>$course->id,'name'=>$extra['name']])) return;
  $m = (object)array_merge(['modulename'=>$modname,'module'=>$DB->get_field('modules','id',['name'=>$modname]),'course'=>$course->id,'section'=>1,'visible'=>1,'visibleoncoursepage'=>1,'introeditor'=>['text'=>'','format'=>FORMAT_HTML,'itemid'=>0],'cmidnumber'=>'','availabilityconditionsjson'=>'{"op":"&","c":[],"showc":[]}','completion'=>0], $extra);
  add_moduleinfo($m,$course); };
$mkmod('quiz',['name'=>'LIVE_ws Quiz API','timeopen'=>0,'timeclose'=>0,'timelimit'=>0,'overduehandling'=>'autosubmit','graceperiod'=>0,'grade'=>10,'attempts'=>0,'grademethod'=>1,
 'questionsperpage'=>1,'navmethod'=>'free','shuffleanswers'=>1,'preferredbehaviour'=>'deferredfeedback','canredoquestions'=>0,'attemptonlast'=>0,'decimalpoints'=>2,'questiondecimalpoints'=>-1,
 'reviewattempt'=>69904,'reviewcorrectness'=>69904,'reviewmarks'=>69904,'reviewspecificfeedback'=>69904,'reviewgeneralfeedback'=>69904,'reviewrightanswer'=>69904,'reviewoverallfeedback'=>69904,
 'quizpassword'=>'','subnet'=>'','browsersecurity'=>'-','delay1'=>0,'delay2'=>0,'showuserpicture'=>0,'showblocks'=>0,'feedbacktext'=>[['text'=>'','format'=>FORMAT_HTML]],'feedbackboundaries'=>[],'completionattemptsexhausted'=>0,'completionpass'=>0,'allowofflineattempts'=>0]);
$mkmod('forum',['name'=>'LIVE_ws Foro API','type'=>'general','forcesubscribe'=>0,'maxbytes'=>0,'maxattachments'=>1,'assessed'=>0,'blockperiod'=>0,'blockafter'=>0,'warnafter'=>0,'trackingtype'=>1]);
$quiz = $DB->get_record('quiz',['course'=>$course->id]);
if ($quiz && $DB->count_records("quiz_slots",["quizid"=>$quiz->id]) < 3) {
  $cm = get_coursemodule_from_instance('quiz',$quiz->id); $ctx = context_module::instance($cm->id); $top = question_get_top_category($ctx->id,true); $cat = $DB->get_record('question_categories',['id'=>$top->id]);
  for($k=1;$k<=3;$k++){ $q=new stdClass;$q->category=$cat->id.','.$cat->contextid;$q->qtype='truefalse';$q->createdby=2;$q->modifiedby=2;
   $f=new stdClass;$f->category=$q->category;$f->name="WS TF $k";$f->questiontext=['text'=>"<p>Afirmacion WS $k</p>",'format'=>FORMAT_HTML];$f->defaultmark=1;$f->penalty=0.33;$f->generalfeedback=['text'=>'','format'=>FORMAT_HTML];$f->correctanswer=$k%2;$f->feedbacktrue=['text'=>'','format'=>FORMAT_HTML];$f->feedbackfalse=['text'=>'','format'=>FORMAT_HTML];$f->status='ready';$f->context=context::instance_by_id($cat->contextid);
   $q->name=$f->name;$q->questiontext=$f->questiontext['text'];$q->questiontextformat=FORMAT_HTML;$q->generalfeedback='';$q->generalfeedbackformat=FORMAT_HTML;$q->defaultmark=1;$q->penalty=0.33;$q->parent=0;$q->stamp=make_unique_id_code();
   $r=question_bank::get_qtype('truefalse')->save_question($q,$f); quiz_add_quiz_question($r->id,$quiz,0,1); }
  echo "quiz slots 3\n"; }
if ($quiz) \mod_quiz\grade_calculator::create(\mod_quiz\quiz_settings::create($quiz->id))->recompute_quiz_sumgrades();
// ---- servicio externo propio
$svcname = 'LIVE_ws_lab';
$funcs = ['core_webservice_get_site_info','core_course_get_courses','core_course_get_contents','core_course_get_courses_by_field','core_enrol_get_enrolled_users','core_enrol_get_users_courses','core_user_create_users','core_user_get_users','core_user_get_users_by_field','enrol_manual_enrol_users',
 'mod_quiz_get_quizzes_by_courses','mod_quiz_start_attempt','mod_quiz_get_attempt_data','mod_quiz_save_attempt','mod_quiz_process_attempt','mod_quiz_get_attempt_review','mod_quiz_get_user_attempts','mod_quiz_get_attempt_access_information','mod_quiz_view_quiz',
 'gradereport_user_get_grade_items','core_grades_get_grade_tree','core_grades_get_gradable_users','core_grades_update_grades','core_grades_get_feedback','core_grades_get_gradeitems','core_message_send_instant_messages','core_calendar_get_calendar_events','core_calendar_get_calendar_monthly_view',
 'mod_forum_add_discussion','mod_forum_get_forums_by_courses','mod_forum_get_forum_discussions','core_user_set_user_preferences','core_user_get_user_preferences','core_course_search_courses','core_enrol_get_course_enrolment_methods','tool_mobile_get_public_config','tool_mobile_get_autologin_key'];
$ws = new webservice(); $svc = $DB->get_record('external_services',['name'=>$svcname]);
if(!$svc){ $svcid = $ws->add_external_service((object)['name'=>$svcname,'shortname'=>'live_ws_lab','enabled'=>1,'restrictedusers'=>0,'downloadfiles'=>1,'uploadfiles'=>1,'component'=>null,'requiredcapability'=>'']); }
else $svcid=$svc->id;
foreach($funcs as $fn){ if($DB->record_exists('external_functions',['name'=>$fn]) && !$DB->record_exists('external_services_functions',['externalserviceid'=>$svcid,'functionname'=>$fn])) $ws->add_external_function_to_service($fn,$svcid); elseif(!$DB->record_exists('external_functions',['name'=>$fn])) echo "NO EXISTE $fn\n"; }
echo "service $svcid\n";
// ---- tokens
$mktok = function($userid) use ($svcid,$DB){ $t=$DB->get_record('external_tokens',['userid'=>$userid,'externalserviceid'=>$svcid]); if($t) return $t->token;
  $sv=$DB->get_record('external_services',['id'=>$svcid]); return \core_external\util::generate_token(EXTERNAL_TOKEN_PERMANENT,$sv,$userid,context_system::instance(),0,"","ws_lab"); };
$tok = ['admin'=>$mktok(2),'teacher'=>$mktok($tid),'student1'=>$mktok($s1)];
file_put_contents(__DIR__.'/tokens.local.json', json_encode(['courseid'=>$course->id,'svcid'=>$svcid,'tokens'=>$tok,'teacherid'=>$tid,'student1id'=>$s1,'student2id'=>$s2],JSON_PRETTY_PRINT));
echo json_encode($tok),"\n";
