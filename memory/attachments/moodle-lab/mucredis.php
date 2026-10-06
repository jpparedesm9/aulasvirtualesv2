<?php
// php mucredis.php on|off  -> mapea la caché de aplicación a Redis (on) o a file (off)
define('CLI_SCRIPT', true); require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
$w = \core_cache\config_writer::instance();
$stores = \core_cache\administration_helper::get_store_instance_summaries();
if (!isset($stores['redis_app'])) { $w->add_store_instance('redis_app','redis',['server'=>'127.0.0.1:6379','prefix'=>'muc_','password'=>'','serializer'=>1,'compressor'=>0]); }
$w = \core_cache\config_writer::instance();
$w->set_mode_mappings([ \core_cache\store::MODE_APPLICATION => ($argv[1]==='on' ? ['redis_app'] : ['default_application']) ,
 \core_cache\store::MODE_SESSION => ['default_session'], \core_cache\store::MODE_REQUEST => ['default_request'] ]);
echo "MUC aplicación -> ".($argv[1]==='on'?'redis_app':'file')."\n";
