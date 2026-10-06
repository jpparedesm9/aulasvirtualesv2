<?php
// Crea el rol 'ws_rest_user' (capability webservice/rest:use a nivel sistema) y lo asigna a ws_teacher y ws_student1.
// Revertir: php revert_ws.php
define('CLI_SCRIPT', true);
require((getenv('MOODLE_DIR') ?: '/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle').'/config.php');
$sys = context_system::instance();
$rid = $DB->get_field('role','id',['shortname'=>'ws_rest_user']);
if(!$rid){ $rid = create_role('WS REST user','ws_rest_user','Lab: puede usar webservice/rest'); set_role_contextlevels($rid,[CONTEXT_SYSTEM]); }
assign_capability('webservice/rest:use', CAP_ALLOW, $rid, $sys->id, true);
foreach(['ws_teacher','ws_student1'] as $u){ $uid=$DB->get_field('user','id',['username'=>$u]); role_assign($rid,$uid,$sys->id); }
echo "role $rid\n";
