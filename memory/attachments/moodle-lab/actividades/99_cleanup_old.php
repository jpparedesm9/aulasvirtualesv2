<?php
require __DIR__.'/lib.php';
$c=$DB->get_record('course',['shortname'=>'LIVE_act_1']); if($c){ delete_course($c,false); o("borrado curso LIVE_act_1 (residuo de la primera prueba)\n"); }
