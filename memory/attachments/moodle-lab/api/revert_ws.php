<?php
// Revierte los cambios globales del laboratorio API (NO borra el curso LIVE_ws_api ni los usuarios ws_*).
define('CLI_SCRIPT', true);
require((getenv('MOODLE_DIR') ?: '/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle').'/config.php');
require_once($CFG->libdir.'/adminlib.php'); require_once($CFG->dirroot.'/mod/lti/locallib.php'); require_once($CFG->dirroot.'/webservice/lib.php');
\core\session\manager::set_user(get_admin());
(new admin_setting_enablemobileservice('enablemobilewebservice','x','x',0))->write_setting('0');           // desactiva moodle_mobile_app
$sys = context_system::instance(); $userrole = $DB->get_record('role',['shortname'=>'user']);
unassign_capability('webservice/rest:use', $userrole->id, $sys->id);                                          // lo había concedido enable mobile
if ($r = $DB->get_record('role',['shortname'=>'ws_rest_user'])) delete_role($r->id);
if ($s = $DB->get_record('external_services',['shortname'=>'live_ws_lab'])) (new webservice())->delete_service($s->id); // borra también sus tokens
$DB->delete_records('external_tokens',['name'=>'ws_lab']);
set_config('webserviceprotocols',''); set_config('enablewebservices',0);
foreach ($DB->get_records_select('lti_types',"name LIKE 'LIVE_ws%'") as $t) lti_delete_type($t->id);       // requiere locallib de lti
echo "revertido\n";
