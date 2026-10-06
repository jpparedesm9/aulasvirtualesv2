<?php
// uso: php snapctl.php begin "etiqueta" | php snapctl.php end   (para medir procesos CLI externos: cron, adhoc)
require __DIR__.'/lib.php';
$GLOBALS['argv0']=$argv; 
if($argv[1]==='begin'){ begin($argv[2]); $T=$GLOBALS['T0']; $T['cpu']=['ru_utime.tv_sec'=>0,'ru_utime.tv_usec'=>0,'ru_stime.tv_sec'=>0,'ru_stime.tv_usec'=>0]; file_put_contents(__DIR__.'/out/state.ser',serialize($T)); }
else { end_(); }
