<?php
// Uso: php bk_recycle.php <courseid>  -> (a) borra una actividad (quiz) -> papelera de curso, (b) la restaura, (c) borra el curso -> papelera de categoría, (d) lo restaura.
// Imprime tiempos y conteos de filas relevantes antes/después de cada paso. Solo toca el curso indicado (curso LIVE_bk_*).
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/course/lib.php'); require_once($CFG->dirroot.'/backup/util/includes/backup_includes.php'); require_once($CFG->dirroot.'/backup/util/includes/restore_includes.php');
\core\session\manager::set_user(get_admin());
$cid=(int)$argv[1];
function snap($label,$cid){ global $DB; $c=\context_course::instance($cid,IGNORE_MISSING);
 $r=['course_modules'=>$DB->count_records('course_modules',['course'=>$cid]),'quiz'=>$DB->count_records('quiz',['course'=>$cid]),
 'tool_recyclebin_course'=>$DB->count_records('tool_recyclebin_course',['courseid'=>$cid]),'tool_recyclebin_category'=>$DB->count_records('tool_recyclebin_category'),
 'files tool_recyclebin'=>$DB->count_records('files',['component'=>'tool_recyclebin']),'bytes tool_recyclebin'=>(int)$DB->get_field_sql("select coalesce(sum(filesize),0) from {files} where component='tool_recyclebin' and filename<>'.'"),
 'backup_controllers'=>$DB->count_records('backup_controllers'),'task_adhoc'=>$DB->count_records('task_adhoc'),'question_bank_entries'=>$DB->count_records('question_bank_entries'),'event(course)'=>$DB->count_records('event',['courseid'=>$cid]),'grade_items(course)'=>$DB->count_records('grade_items',['courseid'=>$cid])];
 echo "[$label] ".json_encode($r)."\n"; }
$qz=$DB->get_record_sql("select cm.id,cm.instance from {course_modules} cm join {modules} m on m.id=cm.module where cm.course=? and m.name='quiz'",[$cid],MUST_EXIST);
snap('inicio',$cid);
$t=microtime(true); course_delete_module($qz->id); printf("(a) course_delete_module(quiz cm %d): %.3fs\n",$qz->id,microtime(true)-$t); snap('tras borrar actividad',$cid);
$bin=new \tool_recyclebin\course_bin($cid); $items=$bin->get_items(); foreach($items as $i){ echo "  item bin: ".json_encode($i)."\n"; }
$item=reset($items);
$t=microtime(true); $bin->restore_item($item); printf("(b) restore_item actividad: %.3fs\n",microtime(true)-$t); snap('tras restaurar actividad',$cid);
$course=get_course($cid); $cat=$course->category;
$t=microtime(true); delete_course($course,false); printf("(c) delete_course con papelera: %.3fs\n",microtime(true)-$t); snap('tras borrar curso',$cid);
$cbin=new \tool_recyclebin\category_bin($cat); $its=$cbin->get_items(); $found=null; foreach($its as $i){ if($i->shortname==$course->shortname){ $found=$i; } } echo "  item category bin: ".json_encode($found)."\n";
$t=microtime(true); $cbin->restore_item($found); printf("(d) restore_item curso: %.3fs\n",microtime(true)-$t);
$new=$DB->get_record('course',['shortname'=>$course->shortname]); echo "  curso restaurado id=".($new?$new->id:'NULL')." (original $cid)\n"; if($new) snap('tras restaurar curso',$new->id);
