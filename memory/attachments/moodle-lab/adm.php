<?php
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->libdir.'/adminlib.php');
\core\session\manager::set_user(get_admin()); $root=admin_get_root(true,true);
function walk($n,$d,&$out,&$tot,&$types){ 
 if($n instanceof admin_settingpage){ $c=0; foreach($n->settings as $s){$c++; $types[get_class($s)]=($types[get_class($s)]??0)+1;} $out[]=[$d,$n->name,$n->visiblename,$c]; $tot+=$c; return $c;}
 if($n instanceof admin_category){ $sum=0; $start=count($out); $out[]=[$d,$n->name,$n->visiblename,0]; $idx=count($out)-1;
   foreach($n->children as $ch){$sum+=walk($ch,$d+1,$out,$tot,$types);} $out[$idx][3]=$sum; return $sum;}
 return 0;}
$out=[];$tot=0;$types=[]; walk($root,0,$out,$tot,$types);
echo "TOTAL_SETTINGS=$tot\n";
foreach($out as [$d,$name,$vis,$c]) if($d<=2 && $c>0) echo str_repeat('  ',$d)."$name|$vis|$c\n";
arsort($types); echo "TYPES\n"; foreach(array_slice($types,0,15,true) as $k=>$v)echo "$k|$v\n";
