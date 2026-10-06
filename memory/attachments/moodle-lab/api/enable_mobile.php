<?php
// Activa el servicio oficial moodle_mobile_app (equivale a marcar "Enable web services for mobile devices"). Revertir: revert_ws.php
define('CLI_SCRIPT', true);
require((getenv('MOODLE_DIR') ?: '/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle').'/config.php');
require_once($CFG->libdir.'/adminlib.php');
\core\session\manager::set_user(get_admin());
$s = new admin_setting_enablemobileservice('enablemobilewebservice','x','x',0);
var_dump($s->write_setting($argv[1] ?? '1'));
