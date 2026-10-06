<?php
// Uso: php bk_delete_user.php <username>  -> delete_user() con tiempo, consultas; muestra el registro mdl_user resultante.
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/user/lib.php');
\core\session\manager::set_user(get_admin());
$u=$DB->get_record('user',['username'=>$argv[1]],'*',MUST_EXIST);
$q0=$DB->perf_get_queries(); $t=microtime(true);
$r=delete_user($u);
printf("delete_user(%d,%s)=%s %.3fs queries=%d\n",$u->id,$u->username,var_export($r,true),microtime(true)-$t,$DB->perf_get_queries()-$q0);
$n=$DB->get_record('user',['id'=>$u->id],'id,username,email,deleted,idnumber,firstname,lastname,picture,auth,suspended,password'); echo json_encode($n),"\n";
