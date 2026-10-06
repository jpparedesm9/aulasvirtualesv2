<?php
// Uso: php bk_bin_restore.php <shortname_del_curso_borrado>  -> restaura desde la papelera de categoría (tool_recyclebin) y mide.
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/course/lib.php'); require_once($CFG->dirroot.'/backup/util/includes/restore_includes.php');
\core\session\manager::set_user(get_admin());
$bin=new \tool_recyclebin\category_bin(1); $f=null; foreach($bin->get_items() as $i){ if($i->shortname===$argv[1]) $f=$i; }
if(!$f){ die("item no encontrado\n"); } echo "item: ".json_encode($f)."\n";
$fs=get_file_storage(); $files=$DB->get_records_sql("select filename,filesize from {files} where component='tool_recyclebin' and itemid=? and filename<>'.'",[$f->id]); echo "ficheros del item: ".json_encode(array_values($files))."\n";
$t=microtime(true); $q=$DB->perf_get_queries(); $bin->restore_item($f);
printf("restore_item: %.1fs queries=%d peak=%.0fMB\n",microtime(true)-$t,$DB->perf_get_queries()-$q,memory_get_peak_usage(true)/1048576);
