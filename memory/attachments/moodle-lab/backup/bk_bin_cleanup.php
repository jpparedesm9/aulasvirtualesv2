<?php
// Uso: php bk_bin_cleanup.php  -> elimina de la papelera de categoría SOLO los items de cursos creados por estos experimentos (shortname LIVE_bk_*, DEMO101_1, 'copying').
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
\core\session\manager::set_user(get_admin());
$bin=new \tool_recyclebin\category_bin(1); $n=0;
foreach($bin->get_items() as $i){ if(preg_match('/^(LIVE_bk_|DEMO101_1$|copying$)/',$i->shortname)){ $bin->delete_item($i); $n++; } }
echo "items borrados de la papelera: $n\n";
