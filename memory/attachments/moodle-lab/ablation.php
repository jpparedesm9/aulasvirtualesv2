<?php
// Variantes controladas por la variable ABL del fichero abl.txt (V0..V5, acumulativas)
$abl = @trim(file_get_contents(__DIR__.'/abl.txt')) ?: 'V0';
$n = (int)substr($abl,1);
if ($n >= 1) { $CFG->debug = 0; $CFG->debugdisplay = 0; }                       // V1: debug off
if ($n >= 2) { $CFG->dboptions['dbpersist'] = true; }                           // V2: conexiones persistentes
if ($n >= 3) { $CFG->session_handler_class = '\core\session\redis';              // V3: sesiones en Redis
               $CFG->session_redis_host = '127.0.0.1'; $CFG->session_redis_port = 6379;
               $CFG->session_redis_prefix = 'sess_'; $CFG->session_redis_acquire_lock_timeout = 120; }
if ($n >= 5) { $CFG->forced_plugin_settings['tool_log']['enabled_stores'] = ''; } // V5: log apagado
if (substr($abl,-1)==='D') { $CFG->debug = 32767; $CFG->debugdisplay = 1; }
