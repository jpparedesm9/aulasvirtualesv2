<?php
// Registra una herramienta LTI 1.3 de forma manual (API PHP lti_add_type) y crea una actividad "Herramienta externa" en el curso LIVE_ws_api.
// Uso: LTI_KEYDIR=... php lti_register.php   (idempotente por nombre)
define('CLI_SCRIPT', true);
require((getenv('MOODLE_DIR') ?: '/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle').'/config.php');
require_once($CFG->dirroot.'/mod/lti/locallib.php'); require_once($CFG->dirroot.'/course/modlib.php');
\core\session\manager::set_user(get_admin());
$keydir = getenv('LTI_KEYDIR'); $pem = file_get_contents("$keydir/tool_public.pem");
$tool = 'http://localhost:9091';
$name = 'LIVE_ws LTI Tool Node';
$type = $DB->get_record('lti_types', ['name'=>$name]);
if (!$type) {
  $t = new stdClass(); $t->state = LTI_TOOL_STATE_CONFIGURED;
  $c = new stdClass();
  $c->lti_typename=$name; $c->lti_toolurl="$tool/launch"; $c->lti_description='Herramienta de prueba (Node) firmada con clave local'; $c->lti_ltiversion=LTI_VERSION_1P3;
  $c->lti_keytype = LTI_RSA_KEY; $c->lti_publickey=$pem; $c->lti_initiatelogin="$tool/login"; $c->lti_redirectionuris="$tool/launch";
  $c->lti_coursevisible=LTI_COURSEVISIBLE_PRECONFIGURED; $c->lti_launchcontainer=LTI_LAUNCH_CONTAINER_DEFAULT;
  $c->lti_sendname=LTI_SETTING_ALWAYS; $c->lti_sendemailaddr=LTI_SETTING_ALWAYS; $c->lti_acceptgrades=LTI_SETTING_DELEGATE;
  $c->lti_contentitem=1; $c->lti_toolurl_ContentItemSelectionRequest="$tool/deeplink";
  $c->ltiservice_gradesynchronization=2; $c->ltiservice_memberships=1; $c->ltiservice_toolsettings=0;
  $c->lti_customparameters="foo=bar\nuser=\$User.username"; $c->lti_organizationid_default=LTI_DEFAULT_ORGID_SITEID;
  $typeid = lti_add_type($t, $c); $type = $DB->get_record('lti_types',['id'=>$typeid]);
}
echo "typeid {$type->id} clientid {$type->clientid}\n";
$course = $DB->get_record('course',['shortname'=>'LIVE_ws_api']);
if (!$DB->record_exists('lti',['course'=>$course->id,'typeid'=>$type->id])) {
  $m = (object)['modulename'=>'lti','module'=>$DB->get_field('modules','id',['name'=>'lti']),'course'=>$course->id,'section'=>2,'visible'=>1,'visibleoncoursepage'=>1,'name'=>'LIVE_ws LTI activity','introeditor'=>['text'=>'','format'=>FORMAT_HTML,'itemid'=>0],
   'typeid'=>$type->id,'toolurl'=>'','securetoolurl'=>'','instructorchoicesendname'=>1,'instructorchoicesendemailaddr'=>1,'instructorchoiceallowroster'=>1,'instructorchoiceallowsetting'=>0,'instructorchoiceacceptgrades'=>1,'instructorcustomparameters'=>'','launchcontainer'=>LTI_LAUNCH_CONTAINER_DEFAULT,
   'resourcekey'=>'','password'=>'','debuglaunch'=>0,'showtitlelaunch'=>1,'showdescriptionlaunch'=>0,'servicesalt'=>'','cmidnumber'=>'','availabilityconditionsjson'=>'{"op":"&","c":[],"showc":[]}','completion'=>0,'grade'=>100,'gradepass'=>0,'lineitemresourceid'=>'','lineitemtag'=>''];
  $cm = add_moduleinfo($m,$course); echo "lti cmid {$cm->coursemodule} instance {$cm->instance}\n";
}
foreach (['lti_types'=>['id'=>$type->id],'lti_types_config'=>['typeid'=>$type->id]] as $t=>$w) foreach ($DB->get_records($t,$w) as $r) { if (isset($r->value) && strlen($r->value)>80) $r->value=substr($r->value,0,60).'...'; echo $t,' ',json_encode($r),"\n"; }
