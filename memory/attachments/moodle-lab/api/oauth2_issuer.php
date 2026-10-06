<?php
// Crea un issuer OAuth2 estándar (plantilla 'google', sin llamadas de red) y un issuer personalizado; vuelca filas. Con --cleanup los borra.
define('CLI_SCRIPT', true);
require((getenv('MOODLE_DIR') ?: '/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle').'/config.php');
\core\session\manager::set_user(get_admin());
use core\oauth2\api; use core\oauth2\issuer;
if (in_array('--cleanup',$argv)) { foreach ($DB->get_records_select('oauth2_issuer',"name LIKE 'LIVE_ws%'") as $i) api::delete_issuer($i->id); echo "borrados\n"; exit; }
$i = api::create_standard_issuer('google'); $r=$i->to_record(); $r->name='LIVE_ws google'; $r->clientid='lab-client'; $r->clientsecret='lab-secret'; (new issuer(0,$r)); 
$i->set('name','LIVE_ws google'); $i->set('clientid','lab-client'); $i->set('clientsecret','lab-secret'); $i->update();
foreach (['oauth2_issuer','oauth2_endpoint','oauth2_user_field_mapping'] as $t) foreach ($DB->get_records($t, $t==='oauth2_issuer'?['name'=>'LIVE_ws google']:['issuerid'=>$i->get('id')]) as $row) { foreach($row as $k=>$v) if(is_string($v)&&strlen($v)>70)$row->$k=substr($v,0,70).'...'; echo $t,' ',json_encode($row),"\n"; }
