<?php
// Emite un registration_token (JWT RS256 firmado con la clave de plataforma de Moodle, igual que startltiadvregistration.php) e imprime el token.
// Después: curl -X POST $BASE/mod/lti/openid-registration.php -H "Authorization: Bearer <token>" -d @payload.json
define('CLI_SCRIPT', true);
require((getenv('MOODLE_DIR') ?: '/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle').'/config.php');
require_once($CFG->dirroot.'/mod/lti/locallib.php');
use mod_lti\local\ltiopenid\registration_helper; use mod_lti\local\ltiopenid\jwks_helper; use Firebase\JWT\JWT;
$now=time(); $sub=registration_helper::get()->new_clientid();
$pk=jwks_helper::get_private_key();
echo JWT::encode(['sub'=>$sub,'scope'=>registration_helper::REG_TOKEN_OP_NEW_REG,'iat'=>$now,'exp'=>$now+3600],$pk['key'],'RS256',$pk['kid']),"\n";
