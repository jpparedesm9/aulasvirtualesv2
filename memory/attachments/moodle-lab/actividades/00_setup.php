<?php
require __DIR__.'/lib.php';
$c=act_course(); o("course {$c->id}\n");
enrol_act(act_user('act_teacher'),$c,'editingteacher');
foreach(range(1,4) as $i) enrol_act(act_user("act_s$i"),$c,'student');
dump("select id,username from {user} where username like 'act_%'");
