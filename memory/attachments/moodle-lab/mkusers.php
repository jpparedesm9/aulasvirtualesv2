<?php
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
require_once($CFG->dirroot.'/user/lib.php'); require_once($CFG->dirroot.'/lib/enrollib.php');
$mk=function($u,$f,$l){global $DB,$CFG;if($e=$DB->get_record('user',['username'=>$u]))return $e->id;
 return user_create_user((object)['username'=>$u,'password'=>'Pass1234!x','firstname'=>$f,'lastname'=>$l,'email'=>"$u@example.com",'auth'=>'manual','confirmed'=>1,'mnethostid'=>$CFG->mnet_localhost_id,'lang'=>'en'],true,false);};
$cid=2; $ctx=context_course::instance($cid);
$ep=enrol_get_plugin('manual'); $inst=$DB->get_record('enrol',['courseid'=>$cid,'enrol'=>'manual']);
$roles=$DB->get_records_menu('role',null,'','shortname,id');
foreach([['teacher1','Ana','Docente','editingteacher'],['student1','Luis','Estudiante','student'],['student2','Marta','Estudiante','student'],['student3','Pedro','Estudiante','student']] as [$u,$f,$l,$r]){
 $id=$mk($u,$f,$l); $ep->enrol_user($inst,$id,$roles[$r]); echo "$u $id $r\n";}
