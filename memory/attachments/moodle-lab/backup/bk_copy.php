<?php
// Uso: php bk_copy.php <courseid> <shortname> <userdata 0|1>  -> encola una copia asíncrona (copy_helper::create_copy) y muestra backup_controllers/adhoc.
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/backup/util/includes/backup_includes.php'); require_once($CFG->dirroot.'/course/lib.php');
\core\session\manager::set_user(get_admin());
[$s,$cid,$short,$ud]=$argv;
$fd=new stdClass; $fd->courseid=(int)$cid; $fd->fullname="LIVE_bk_$short"; $fd->shortname="LIVE_bk_$short"; $fd->category=1; $fd->visible=1; $fd->startdate=time(); $fd->enddate=0; $fd->idnumber=''; $fd->userdata=(int)$ud;
if($ud){ foreach($DB->get_records('role') as $r){ if(in_array($r->shortname,['student','editingteacher'])){ $k='role_'.$r->id; $fd->$k=$r->id; } } }
$copydata=\copy_helper::process_formdata($fd);
$t=microtime(true); $ids=\copy_helper::create_copy($copydata);
printf("create_copy %.3fs ids=%s\n",microtime(true)-$t,json_encode($ids));
foreach($DB->get_records('backup_controllers',['backupid'=>$ids['backupid']]) + $DB->get_records('backup_controllers',['backupid'=>$ids['restoreid']]) as $r){ printf("  controller id=%d op=%s type=%s itemid=%d status=%d purpose=%d execution=%d progress=%s\n",$r->id,$r->operation,$r->type,$r->itemid,$r->status,$r->purpose,$r->execution,$r->progress); }
echo "copies visibles: ",json_encode(array_map(fn($c)=>['bk'=>$c->backupid,'status'=>$c->status,'progress'=>$c->progress,'dest'=>$c->destination??null],\copy_helper::get_copies(get_admin()->id,(int)$cid))),"\n";
