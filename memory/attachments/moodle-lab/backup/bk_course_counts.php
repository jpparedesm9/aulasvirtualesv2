<?php
// Uso: php bk_course_counts.php <courseid>  -> TSV tabla<TAB>filas de TODO lo que cuelga de un curso (columnas course/courseid + joins indirectos + por contexto).
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
$cid=(int)$argv[1]; $out=[];
// 1. tablas con columna course / courseid
$cols=$DB->get_records_sql("select table_name||'.'||column_name k, table_name t, column_name c from information_schema.columns where table_schema='public' and table_name like ? and column_name in ('course','courseid') order by 2",[$CFG->prefix.'%']);
foreach($cols as $r){ $t=substr($r->t,strlen($CFG->prefix)); $out["$t.{$r->c}"]=$DB->count_records($t,[$r->c=>$cid]); }
// 2. por contexto: contexto curso + contextos de módulos + bloques
$cc=\context_course::instance($cid,IGNORE_MISSING); $ctxids=$cc?$DB->get_fieldset_sql("select id from {context} where id=? or path like ?",[$cc->id,$cc->path.'/%']):[];
$in=$ctxids?implode(',',$ctxids):'0';
$q=[
 'context (curso+cm+bloques)'=>"select count(*) from {context} where id in ($in)",
 'role_assignments (en esos contextos)'=>"select count(*) from {role_assignments} where contextid in ($in)",
 'role_capabilities (overrides)'=>"select count(*) from {role_capabilities} where contextid in ($in)",
 'files (en esos contextos)'=>"select count(*) from {files} where contextid in ($in)",
 'question_categories (en esos contextos)'=>"select count(*) from {question_categories} where contextid in ($in)",
 'question_bank_entries'=>"select count(*) from {question_bank_entries} e join {question_categories} c on c.id=e.questioncategoryid where c.contextid in ($in)",
 'question_versions'=>"select count(*) from {question_versions} v join {question_bank_entries} e on e.id=v.questionbankentryid join {question_categories} c on c.id=e.questioncategoryid where c.contextid in ($in)",
 'question_references (usingcontext)'=>"select count(*) from {question_references} where usingcontextid in ($in)",
 'question_set_references (usingcontext)'=>"select count(*) from {question_set_references} where usingcontextid in ($in)",
 'quiz_slots'=>"select count(*) from {quiz_slots} s join {quiz} q on q.id=s.quizid where q.course=$cid",
 'quiz_attempts'=>"select count(*) from {quiz_attempts} a join {quiz} q on q.id=a.quiz where q.course=$cid",
 'question_usages (mod_quiz)'=>"select count(*) from {question_usages} u join {quiz_attempts} a on a.uniqueid=u.id join {quiz} q on q.id=a.quiz where q.course=$cid",
 'question_attempts'=>"select count(*) from {question_attempts} qa join {quiz_attempts} a on a.uniqueid=qa.questionusageid join {quiz} q on q.id=a.quiz where q.course=$cid",
 'question_attempt_steps'=>"select count(*) from {question_attempt_steps} s join {question_attempts} qa on qa.id=s.questionattemptid join {quiz_attempts} a on a.uniqueid=qa.questionusageid join {quiz} q on q.id=a.quiz where q.course=$cid",
 'quiz_grades'=>"select count(*) from {quiz_grades} g join {quiz} q on q.id=g.quiz where q.course=$cid",
 'grade_grades'=>"select count(*) from {grade_grades} g join {grade_items} i on i.id=g.itemid where i.courseid=$cid",
 'grade_grades_history'=>"select count(*) from {grade_grades_history} g join {grade_items} i on i.id=g.itemid where i.courseid=$cid",
 'grade_categories'=>"select count(*) from {grade_categories} where courseid=$cid",
 'assign_submission'=>"select count(*) from {assign_submission} s join {assign} a on a.id=s.assignment where a.course=$cid",
 'assign_grades'=>"select count(*) from {assign_grades} s join {assign} a on a.id=s.assignment where a.course=$cid",
 'forum_discussions/posts'=>"select count(*) from {forum_posts} p join {forum_discussions} d on d.id=p.discussion where d.course=$cid",
 'user_enrolments'=>"select count(*) from {user_enrolments} ue join {enrol} e on e.id=ue.enrolid where e.courseid=$cid",
 'event (calendario, courseid)'=>"select count(*) from {event} where courseid=$cid",
 'course_modules_completion'=>"select count(*) from {course_modules_completion} c join {course_modules} m on m.id=c.coursemoduleid where m.course=$cid",
 'groups_members'=>"select count(*) from {groups_members} gm join {groups} g on g.id=gm.groupid where g.courseid=$cid",
 'tool_recyclebin_course'=>"select count(*) from {tool_recyclebin_course} where courseid=$cid",
 'logstore_standard_log (courseid)'=>"select count(*) from {logstore_standard_log} where courseid=$cid",
 'block_instances (contexto curso)'=>"select count(*) from {block_instances} b join {context} c on c.id=b.parentcontextid where c.contextlevel=50 and c.instanceid=$cid",
];
foreach($q as $k=>$sql){ $out[$k]=$DB->count_records_sql($sql); }
ksort($out); foreach($out as $k=>$v){ if($v>0 || isset($argv[2])) echo "$k\t$v\n"; }
