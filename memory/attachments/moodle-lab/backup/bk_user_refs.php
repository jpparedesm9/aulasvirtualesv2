<?php
// Uso: php bk_user_refs.php <userid>  -> TSV tabla.columna<TAB>filas de TODAS las columnas userid/usermodified/useridfrom/useridto/relateduserid/authorid/... que referencian al usuario.
define('CLI_SCRIPT', true);
require('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/config.php');
$uid=(int)$argv[1];
$cols=$DB->get_records_sql("select table_name||'.'||column_name k, table_name t, column_name c from information_schema.columns where table_schema='public' and table_name like ? and (column_name in ('userid','usermodified','useridfrom','useridto','relateduserid','realuserid','authorid','createdby','modifiedby','creatorid','touserid','teacherid','reviewerid','submitterid','ownerid','requesterid','reviewedby','assignedto','lastmodifiedby','recipientid','sentby','senderid','candidateuserid','useridfrom') ) and data_type in ('bigint','integer') order by 2,3",[$CFG->prefix.'%']);
foreach($cols as $r){ $t=substr($r->t,strlen($CFG->prefix)); $n=$DB->count_records($t,[$r->c=>$uid]); if($n) echo "$t.{$r->c}\t$n\n"; }
$ctx=context_user::instance($uid,IGNORE_MISSING); if($ctx){ echo "files(contexto usuario)\t".$DB->count_records('files',['contextid'=>$ctx->id])."\n"; echo "context(usuario)\t1\n"; }
