<?php
// Validación empírica de casos dorados de permisos (G01-G15 + extras) y restricciones/finalización (TC-01..TC-15 + trampas).
// Uso:  php -d max_input_vars=6000 validacion-permisos-restricciones.php [A|B|all]
// Env:  MOODLE_DIR (raíz de Moodle 5.0.x con config.php), RESULTS_JSON (salida).
// Crea cursos LIVE_perm_<HHMMSS>_* y usuarios perm_* (pass Pass1234!x). No toca config global (contextlocking solo en memoria).
use core_availability\info_module;
// Harness común: validación empírica de casos dorados (permisos G01-G15, restricciones TC-01..TC-15)
define('CLI_SCRIPT', true);
require((getenv('MOODLE_DIR') ?: '/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle').'/config.php');
require_once($CFG->dirroot.'/user/lib.php'); require_once($CFG->dirroot.'/lib/enrollib.php');
require_once($CFG->dirroot.'/course/lib.php'); require_once($CFG->dirroot.'/lib/completionlib.php');
require_once($CFG->dirroot.'/lib/gradelib.php'); require_once($CFG->dirroot.'/group/lib.php');
require_once($CFG->libdir.'/testing/generator/lib.php');
foreach (['activity','grade','course','date','duration','role','self','unenrol'] as $_k) { require_once($CFG->dirroot.'/completion/criteria/completion_criteria_'.$_k.'.php'); }
require_once($CFG->dirroot.'/completion/completion_aggregation.php'); require_once($CFG->dirroot.'/completion/completion_completion.php'); require_once($CFG->dirroot.'/completion/completion_criteria_completion.php');
$ADM = get_admin();
\core\session\manager::set_user($ADM);
$GLOBALS['RESULTS'] = [];
$GLOBALS['GEN'] = new testing_data_generator();
function T(string $id, string $scen, string $exp, $obs, string $why = '') {
    if (is_bool($obs)) { $obs = $obs ? 'true' : 'false'; }
    if (is_array($obs)) { $obs = implode('; ', array_map(fn($x)=> is_bool($x) ? ($x?'true':'false') : (string)$x, $obs)); }
    $ok = (trim($exp) === trim((string)$obs)) ? 'OK' : 'DIFF';
    $GLOBALS['RESULTS'][] = compact('id','scen','exp','obs','ok','why');
    echo sprintf("%-8s %-4s exp=[%s] obs=[%s]\n", $id, $ok, $exp, $obs);
}
function B($v) { return $v ? 'true' : 'false'; }
function uget(string $username, array $extra = []) {
    global $DB, $CFG;
    if ($u = $DB->get_record('user', ['username'=>$username, 'deleted'=>0])) { return $u; }
    return $GLOBALS['GEN']->create_user(array_merge(['username'=>$username,'password'=>'Pass1234!x','firstname'=>$username,'lastname'=>'Perm','email'=>$username.'@example.com'], $extra));
}
function rid(string $short) { global $DB; return (int)$DB->get_field('role','id',['shortname'=>$short], MUST_EXIST); }
function reset_caches() { accesslib_clear_all_caches(true); \course_modinfo::clear_instance_cache(); }
function has($cap, $ctx, $user = null, $doanything = true) { reset_caches(); return has_capability($cap, $ctx, $user, $doanything); }
function ovr($role, $cap, $perm, $ctx) { assign_capability($cap, $perm, rid($role), $ctx->id, true); reset_caches(); }
function unovr($role, $cap, $ctx) { unassign_capability($cap, rid($role), $ctx->id); reset_caches(); }
function login($u) { \core\session\manager::set_user(is_object($u) ? $u : \core_user::get_user($u)); unset($GLOBALS['USER']->access); reset_caches(); }

// ---------- Parte A ----------
// Parte A: permisos G01..G15
function runA() {
    global $DB, $CFG, $ADM, $GEN, $USER;
    $tag = 'LIVE_perm_' . date('His');
    $catA = $GEN->create_category(['name'=>$tag.'_catA']); $catB = $GEN->create_category(['name'=>$tag.'_catB']);
    $c45 = $GEN->create_course(['fullname'=>$tag.'_c45','shortname'=>$tag.'_c45','category'=>$catA->id]);
    $c46 = $GEN->create_course(['fullname'=>$tag.'_c46','shortname'=>$tag.'_c46','category'=>$catA->id]);
    $c50 = $GEN->create_course(['fullname'=>$tag.'_c50','shortname'=>$tag.'_c50','category'=>$catB->id]);
    $f212 = $GEN->create_module('forum', ['course'=>$c45->id]);
    $q213 = $GEN->create_module('quiz', ['course'=>$c45->id]);
    $f214 = $GEN->create_module('forum', ['course'=>$c46->id]);
    $x45 = context_course::instance($c45->id); $x46 = context_course::instance($c46->id); $x50 = context_course::instance($c50->id);
    $x212 = context_module::instance($f212->cmid); $x213 = context_module::instance($q213->cmid); $x214 = context_module::instance($f214->cmid);
    $xA = context_coursecat::instance($catA->id);
    $u10 = uget('perm_u10'); $u11 = uget('perm_u11'); $u12 = uget('perm_u12'); $u13 = uget('perm_u13');
    $ENR = enrol_get_plugin('manual');
    $inst = $DB->get_record('enrol', ['courseid'=>$c45->id,'enrol'=>'manual']);
    $ENR->enrol_user($inst, $u10->id, rid('student'));
    $ENR->enrol_user($inst, $u11->id, rid('editingteacher'));
    role_assign(rid('manager'), $u12->id, $xA->id);
    $guest = guest_user();
    $RP = 'mod/forum:replypost'; $VD = 'mod/forum:viewdiscussion'; $CU = 'moodle/course:update';
    echo "ctx paths: 45={$x45->path} 212={$x212->path} 46={$x46->path} 50={$x50->path}\n";
    // G01
    T('G01','student en c45; foro 212','true', has($RP,$x212,$u10));
    T('G02','u10 en foro de otro curso (214)','false', has($RP,$x214,$u10));
    ovr('student',$RP,CAP_PREVENT,$x212);
    T('G03','override PREVENT student en 212','false', has($RP,$x212,$u10));
    T('G04','mismo override, hermano 213 (replypost no aplica al quiz; se mide en el foro 212 vs. cmid del quiz)','true', has($RP,$x213,$u10));
    unovr('student',$RP,$x212);
    ovr('student',$CU,CAP_ALLOW,$x45);
    T('G05','override ALLOW course:update en curso 45 (45,212,46)','true; true; false', [has($CU,$x45,$u10), has($CU,$x212,$u10), has($CU,$x46,$u10)]);
    unovr('student',$CU,$x45);
    ovr('student',$RP,CAP_PROHIBIT,$xA); ovr('student',$RP,CAP_ALLOW,$x212);
    T('G06','PROHIBIT en cat A + ALLOW en 212 (u10; u12)','false; true', [has($RP,$x212,$u10), has($RP,$x212,$u12)]);
    unovr('student',$RP,$xA); unovr('student',$RP,$x212);
    // G07 / G08
    role_assign(rid('student'),$u11->id,$x45->id);
    ovr('editingteacher',$RP,CAP_PREVENT,$x212);
    T('G07','u11 ET+student; PREVENT ET en 212','true', has($RP,$x212,$u11));
    unovr('editingteacher',$RP,$x212);
    ovr('student',$RP,CAP_PROHIBIT,$x45);
    T('G08','u11 ET+student; PROHIBIT student en 45','false', has($RP,$x212,$u11));
    unovr('student',$RP,$x45);
    role_unassign(rid('student'),$u11->id,$x45->id);
    // G09
    $acc = get_user_capability_course($CU, $u12->id, false, 'shortname');
    $ids = $acc ? array_map(fn($c)=>(int)$c->id, array_values($acc)) : [];
    sort($ids);
    T('G09','manager en cat A (46 / 50 / accessibleCourses)','true; false; c45,c46 incluidos y c50 excluido',
      [has($CU,$x46,$u12), has($CU,$x50,$u12), (in_array($c45->id,$ids)&&in_array($c46->id,$ids)&&!in_array($c50->id,$ids)?'c45,c46 incluidos y c50 excluido':'otro:'.implode(',',$ids))]);
    // G10
    $QA = 'mod/quiz:attempt';
    $a = has($QA,$x213,$u11);
    login($u11);
    role_switch(rid('student'), $x45);
    reset_caches(); // limpia solo cachés; rsw vive en $USER->access
    // reset_caches no debe borrar rsw: comprobamos
    $rsw = !empty($USER->access['rsw']);
    $b1 = has_capability($QA,$x213); $b2 = has_capability($CU,$x45); $b3 = has_capability($CU,$x46);
    T('G10','u11 ET; (a) sin switch quiz:attempt; (b) switch student en 45: attempt/213, course:update/45, /46','false; true; false; false', [$a,$b1,$b2,$b3], 'rsw presente tras reset_caches='.B($rsw));
    $USER->access['rsw']=[]; 
    login($ADM);
    // G11
    $x = has($CU,$x46,$ADM); $y = has($CU,$x46,$ADM,false);
    login($ADM); role_switch(rid('student'), $x45);
    $z1 = has_capability($CU,$x45); $z2 = has_capability($CU,$x46);
    $USER->access['rsw']=[];
    login($u10); $w = has_capability($CU,$x46,$ADM->id);
    login($ADM);
    T('G11','siteadmin: has; doanything=false; switch student en 45 -> 45, 46; consultado desde otro usuario','true; false; false; true; true', [$x,$y,$z1,$z2,$w]);
    // G12
    $gA = has($RP,$x212,$guest); $gB = has('moodle/user:editownprofile',context_system::instance(),$guest); $gC = has($VD,$x212,$guest);
    T('G12','guest: replypost, editownprofile, viewdiscussion','false; false; true', [$gA,$gB,$gC]);
    // G13
    T('G13','user sin RAs: editownprofile, replypost; anónimo (0) editownprofile','true; false; false', [has('moodle/user:editownprofile',$x212,$u13), has($RP,$x212,$u13), has('moodle/user:editownprofile',context_system::instance(),0)]);
    // G14 (contextlocking solo en memoria del proceso)
    $CFG->contextlocking = 1; $CFG->contextlockappliestoadmin = 0;
    $x45->set_locked(true); reset_caches();
    $x45 = context_course::instance($c45->id); $x212 = context_module::instance($f212->cmid);
    $g1 = has($RP,$x212,$u10); $g2 = has($VD,$x212,$u10); $g3 = has($RP,$x212,$u12);
    $g4 = has($RP,$x212,$ADM); $CFG->contextlockappliestoadmin = 1; $g5 = has($RP,$x212,$ADM); $CFG->contextlockappliestoadmin = 0;
    $MC = 'moodle/site:managecontextlocks';
    $g6a = has($MC,$x45,$u10);
    ovr('student',$MC,CAP_ALLOW,$x45); $g6b = has($MC,$x45,$u10); unovr('student',$MC,$x45);
    $x45->set_locked(false); $CFG->contextlocking = 0; reset_caches();
    T('G14','curso 45 bloqueado (contextlocking en memoria): u10 reply; u10 viewdiscussion; u12 reply; admin reply (sin / con lockAppliesToAdmin); managecontextlocks u10 sin cap / con ALLOW override','false; true; false; true; false; false; true', [$g1,$g2,$g3,$g4,$g5,$g6a,$g6b]);
    // G15
    $inst = $DB->get_record('enrol',['courseid'=>$c45->id,'enrol'=>'manual']);
    $ENR->update_user_enrol($inst, $u10->id, ENROL_USER_SUSPENDED);
    reset_caches();
    $h1 = has($RP,$x212,$u10); $h2 = is_enrolled($x45,$u10,'',true); $h3 = is_enrolled($x45,$u10,'',false);
    $en = get_enrolled_users($x45, $RP, 0, 'u.id', null, 0, 0, true); $h4 = isset($en[$u10->id]);
    $en2 = get_enrolled_users($x45, $RP, 0, 'u.id', null, 0, 0, false); $h5 = isset($en2[$u10->id]);
    $ra = $DB->record_exists('role_assignments',['userid'=>$u10->id,'contextid'=>$x45->id,'roleid'=>rid('student')]);
    $ENR->update_user_enrol($inst, $u10->id, ENROL_USER_ACTIVE);
    T('G15','matrícula suspendida u10: has replypost; is_enrolled onlyactive; is_enrolled any; enrolledWithCap(active) contiene; (any) contiene; RA intacto','true; false; true; false; true; true', [$h1,$h2,$h3,$h4,$h5,$ra]);
    // Extra: capacidad de rol en categoría con is_enrolled false (u12 no matriculado)
    T('G16x','extra: manager de categoría NO está matriculado en 45 (is_enrolled) pero has course:view','false; true', [is_enrolled($x45,$u12,'',true), has('moodle/course:view',$x45,$u12)]);
    // switch role extra: sin switch, course:update para u11 en 46 (no ET allí)
    T('G17x','extra: u11 ET en 45 consulta course:update en 46','false', has($CU,$x46,$u11));

    // Extras (no estaban en la nota; se miden para cerrar dudas del algoritmo)
    ovr('student',$RP,CAP_ALLOW,$x45); ovr('student',$RP,CAP_PREVENT,$x212);
    $e1 = has($RP,$x212,$u10); unovr('student',$RP,$x212); unovr('student',$RP,$x45);
    T('G18x','extra: ALLOW en curso + PREVENT en módulo (el más cercano gana)','false', $e1);
    ovr('student',$RP,CAP_PREVENT,$x45); ovr('student',$RP,CAP_ALLOW,$x212);
    $e2 = has($RP,$x212,$u10); unovr('student',$RP,$x212); unovr('student',$RP,$x45);
    T('G19x','extra: PREVENT en curso + ALLOW en módulo (el más cercano gana; el ALLOW del módulo reabre)','true', $e2);
    ovr('student',$RP,CAP_PREVENT,$xA);
    $e3 = has($RP,$x212,$u10); unovr('student',$RP,$xA);
    T('G20x','extra: PREVENT en categoría A (sin otro permiso más cercano) anula el ALLOW de /1','false', $e3);
    ovr('user',$RP,CAP_ALLOW,$x45);
    $e4 = [has($RP,$x212,$u13), has($RP,$x212,$u12)]; unovr('user',$RP,$x45);
    T('G21x','extra: override ALLOW del rol implícito "user" en curso 45: u13 (sin RAs, sin matrícula) obtiene replypost en 45','true; true', $e4);
    $DB->set_field('user','suspended',1,['id'=>$u10->id]); $e5 = has($RP,$x212,$u10); $DB->set_field('user','suspended',0,['id'=>$u10->id]);
    T('G22x','extra: cuenta de usuario suspendida (user.suspended=1): has_capability no lo mira','true', $e5);
}

// ---------- Parte B (restricciones) ----------
// ---------- helpers de restricciones ----------
function mkcourse($tag, $name) {
    global $GEN;
    return $GEN->create_course(['fullname'=>"{$tag}_$name",'shortname'=>"{$tag}_$name",'enablecompletion'=>1,'numsections'=>3]);
}
function mkpage($course, $o = []) { global $GEN; return $GEN->create_module('page', array_merge(['course'=>$course->id], $o)); }
function setav($courseid, $cmid, $json) {
    global $DB; $DB->set_field('course_modules','availability', is_string($json)||$json===null ? $json : json_encode($json), ['id'=>$cmid]);
    rebuild_course_cache($courseid, true); reset_caches();
}
function J($op, $c, $show) { // show: bool (| / !&) o array (& / !|)
    $o = ['op'=>$op,'c'=>$c]; if (is_array($show)) { $o['showc']=$show; } else { $o['show']=$show; } return $o;
}
function jdate($d,$t){ return ['type'=>'date','d'=>$d,'t'=>(int)$t]; }
function jgrp($id){ return ['type'=>'group','id'=>(int)$id]; }
function jcomp($cm,$e){ return ['type'=>'completion','cm'=>(int)$cm,'e'=>(int)$e]; }
function jgrade($id,$min,$max){ $o=['type'=>'grade','id'=>(int)$id]; if($min!==null)$o['min']=$min; if($max!==null)$o['max']=$max; return $o; }
function jprof($f,$op,$v){ $o=['type'=>'profile','sf'=>$f,'op'=>$op]; if($v!==null)$o['v']=$v; return $o; }
function st($courseid, $cmid, $userid, &$info = null) {
    reset_caches(); \cache::make('availability_grade','scores')->purge(); \cache::make('availability_grade','items')->purge();
    $mi = get_fast_modinfo($courseid, $userid); $cm = $mi->get_cm($cmid);
    $info = finfo($cm->availableinfo, $courseid);
    if ($cm->uservisible) { return 'AVAILABLE'; }
    return $info !== '' ? 'LOCKED_VISIBLE' : 'HIDDEN';
}
function finfo($ai,$courseid){ if ($ai===null||$ai==='') return ''; $h=\core_availability\info::format_info($ai,$courseid); return trim(preg_replace('/\s+/',' ', html_entity_decode(strip_tags((string)$h)))); }
function avail($courseid,$cmid,$userid) { // cm->available (puro, sin bypass)
    reset_caches(); $mi=get_fast_modinfo($courseid,$userid); return B($mi->get_cm($cmid)->available);
}
function setstate($courseid, $cmid, $userid, $state) {
    global $DB; $course=get_course($courseid); $c=new completion_info($course); $cm=get_coursemodule_from_id('',$cmid,$courseid,false,MUST_EXIST);
    $d=$c->get_data($cm,false,$userid); $d->completionstate=$state; $d->timemodified=time(); $c->internal_set_data($cm,$d,true);
    reset_caches();
}
function tnow($t=0){ \availability_date\condition::set_current_time_for_test($t); reset_caches(); }

function runB() {
    global $DB, $CFG, $ADM, $GEN, $USER;
    $tag = 'LIVE_perm_' . date('His');
    $now = time(); $FUT = $now + 7*3600; $PAST = $now - 7*3600;
    $c = mkcourse($tag,'avail');
    $G  = $GEN->create_group(['courseid'=>$c->id,'name'=>'G1']);
    $G2 = $GEN->create_group(['courseid'=>$c->id,'name'=>'G2']);
    $ing = $GEN->create_grouping(['courseid'=>$c->id,'name'=>'Gp']);
    $GEN->create_grouping_group(['groupingid'=>$ing->id,'groupid'=>$G2->id]);
    $sIn = uget('perm_sin'); $sOut = uget('perm_sout'); $sAll = uget('perm_sall'); $tch = uget('perm_tch');
    foreach ([$sIn,$sOut,$sAll] as $u) { $GEN->enrol_user($u->id,$c->id,'student'); }
    $GEN->enrol_user($tch->id,$c->id,'editingteacher');
    $GEN->create_group_member(['groupid'=>$G->id,'userid'=>$sIn->id]);
    $GEN->create_group_member(['groupid'=>$G->id,'userid'=>$sAll->id]);
    $ctxc = context_course::instance($c->id);
    ovr('student','moodle/site:accessallgroups',CAP_PREVENT,$ctxc); // base
    unovr('student','moodle/site:accessallgroups',$ctxc);
    $pg = fn() => mkpage($c);
    // ---- TC-01
    $p = $pg(); $json = J('&',[jdate('>=',$FUT), jgrp($G->id)],[true,false]);
    setav($c->id,$p->cmid,$json); tnow(0);
    $r1 = st($c->id,$p->cmid,$sOut->id); $r2 = st($c->id,$p->cmid,$sIn->id,$i2);
    tnow($FUT+10); $r3 = st($c->id,$p->cmid,$sOut->id); $r4 = st($c->id,$p->cmid,$sIn->id); tnow(0);
    T('TC-01a','AND [date>=T futuro (showc=true), group G (showc=false)]: S fuera de G, now<T','HIDDEN',$r1);
    T('TC-01b','idem: S en G, now<T (estado; el motivo solo debe ser fecha)','LOCKED_VISIBLE',$r2,"info='$i2'");
    T('TC-01b2','idem: texto del motivo contiene fecha y NO grupo','date-only', (stripos($i2,'from')!==false && stripos($i2,'group')===false)?'date-only':"otro: $i2");
    T('TC-01c','idem: S fuera de G, now>=T','HIDDEN',$r3);
    T('TC-01d','idem: S en G, now>=T','AVAILABLE',$r4);
    // ---- TC-02
    $X = mkpage($c,['completion'=>1]); $p = $pg();
    setav($c->id,$p->cmid,J('|',[jgrp($G->id),jcomp($X->cmid,1)],true));
    $a = st($c->id,$p->cmid,$sOut->id,$ia);
    setstate($c->id,$X->cmid,$sOut->id,COMPLETION_COMPLETE); $b = st($c->id,$p->cmid,$sOut->id);
    setstate($c->id,$X->cmid,$sOut->id,COMPLETION_INCOMPLETE);
    setav($c->id,$p->cmid,J('|',[jgrp($G->id),jcomp($X->cmid,1)],false)); $d = st($c->id,$p->cmid,$sOut->id);
    T('TC-02a','OR show=true [group G, completion X e=1]; S sin G, X incompleto','LOCKED_VISIBLE',$a,"info='$ia'");
    T('TC-02a2','idem: el motivo menciona ambos ("alguno de" grupo y finalización)','both', (stripos($ia,'belong')!==false && stripos($ia,'complete')!==false && stripos($ia,'any of')!==false)?'both':"otro: $ia");
    T('TC-02b','idem: X=COMPLETE','AVAILABLE',$b);
    T('TC-02c','OR show=false, sin cumplir ninguna','HIDDEN',$d);
    // ---- TC-03
    $sCity = uget('perm_scity'); $GEN->enrol_user($sCity->id,$c->id,'student'); $DB->set_field('user','city','Bogota',['id'=>$sCity->id]);
    $sNone = $sOut; $DB->set_field('user','city','Cali',['id'=>$sOut->id]);
    $p = $pg(); setav($c->id,$p->cmid,J('!|',[jgrp($G->id),jprof('city','isequalto','Bogota')],[true,true]));
    $r1=st($c->id,$p->cmid,$sIn->id,$i1); $r2=st($c->id,$p->cmid,$sCity->id,$i2); $r3=st($c->id,$p->cmid,$sNone->id);
    T('TC-03a','NOT-OR [group G, city=Bogota]: S en G (city vacía)','LOCKED_VISIBLE',$r1,"info='$i1'");
    T('TC-03b','idem: S ciudad Bogota sin grupo','LOCKED_VISIBLE',$r2,"info='$i2'");
    T('TC-03c','idem: S sin grupo y ciudad Cali','AVAILABLE',$r3);
    T('TC-03d','texto negado del motivo para S en G ("must not belong to group")','neg', (stripos($i1,'not')!==false && stripos($i1,'G1')!==false)?'neg':"otro: $i1");
    // ---- TC-04
    ovr('student','moodle/site:accessallgroups',CAP_ALLOW,$ctxc);
    $p = $pg(); setav($c->id,$p->cmid,J('!|',[jgrp($G->id)],[true]));
    $hasIgn = has('moodle/course:ignoreavailabilityrestrictions',$ctxc,$sAll);
    $r1 = st($c->id,$p->cmid,$sAll->id); $r1b = avail($c->id,$p->cmid,$sAll->id);
    $r2 = st($c->id,$p->cmid,$sIn->id); // alumno en G pero sin override? (el override es del rol student => también lo tiene)
    unovr('student','moodle/site:accessallgroups',$ctxc);
    $r3 = st($c->id,$p->cmid,$sIn->id);
    T('TC-04a','NOT-OR [group G]; sAll miembro de G con accessallgroups (vía override student) y SIN ignoreavailability: cm->available','true',$r1b,'ignoreavailability='.B($hasIgn));
    T('TC-04b','idem: estado','AVAILABLE',$r1);
    T('TC-04c','idem: otro alumno en G también tiene accessallgroups por el override (mismo rol) => AVAILABLE','AVAILABLE',$r2);
    T('TC-04d','sin override: alumno en G bajo NOT','LOCKED_VISIBLE',$r3);
    // ---- TC-05 grade
    $gi = new grade_item(['courseid'=>$c->id,'itemtype'=>'manual','itemname'=>'perm_manual','grademin'=>0,'grademax'=>100], false); $gi->insert();
    $u5 = uget('perm_s5'); $GEN->enrol_user($u5->id,$c->id,'student');
    $p = $pg(); $p2 = $pg();
    setav($c->id,$p->cmid,J('&',[jgrade($gi->id,50,100)],[true]));
    setav($c->id,$p2->cmid,J('!&',[jgrade($gi->id,50,100)],true));
    $rows = [['sin nota',null],['49.99',49.99],['50',50],['99.99',99.99],['100',100]];
    $expPlain = ['false','false','true','true','false']; $expNot = ['true','true','false','false','true'];
    foreach ($rows as $k=>[$lab,$v]) {
        if ($v===null) { $g = grade_grade::fetch(['itemid'=>$gi->id,'userid'=>$u5->id]); if ($g) { $g->delete('test'); } }
        else { $gi->update_final_grade($u5->id,$v,'test'); }
        reset_caches(); \cache::make('availability_grade','scores')->purge();
        T("TC-05-".($k+1),"grade min=50 max=100 (rango 0-100), nota $lab: available",$expPlain[$k],avail($c->id,$p->cmid,$u5->id));
        T("TC-05-".($k+1).'N',"idem envuelto en !&, nota $lab: available",$expNot[$k],avail($c->id,$p2->cmid,$u5->id));
    }
    // ---- TC-06 tabla de verdad completion
    $A6 = mkpage($c,['completion'=>1]); $u6 = uget('perm_s6'); $GEN->enrol_user($u6->id,$c->id,'student');
    $exp6 = [ // estado => [e=1,e=0,e=2,e=3]
      0=>['false','true','false','false'], 1=>['true','false','false','false'], 2=>['true','false','true','false'], 3=>['false','true','false','true']];
    $E = [1,0,2,3]; $pp=[];
    foreach ($E as $e) { $pp[$e]=$pg(); setav($c->id,$pp[$e]->cmid,J('&',[jcomp($A6->cmid,$e)],[true])); }
    foreach ($exp6 as $state=>$row) {
        setstate($c->id,$A6->cmid,$u6->id,$state);
        foreach ($E as $i=>$e) T("TC-06-s{$state}e{$e}","completion A estado=$state, condición e=$e: available",$row[$i],avail($c->id,$pp[$e]->cmid,$u6->id));
    }
    // ---- TC-07 objetivo borrado bajo NOT y "actividad previa"
    $p = $pg(); $dead = mkpage($c,['completion'=>1]);
    setav($c->id,$p->cmid,J('!|',[jcomp($dead->cmid,1)],[true]));
    // borrar el objetivo realmente
    course_delete_module($dead->cmid); reset_caches(); // síncrono
    $DB->set_field('course_modules','deletioninprogress',0,['id'=>$dead->cmid]); // por si queda
    $r1 = avail($c->id,$p->cmid,$u6->id);
    $r1b = $DB->record_exists('course_modules',['id'=>$dead->cmid]) ? 'cm sigue en BD' : 'cm borrado de BD';
    T('TC-07a','NOT-OR [completion cm borrado e=1]: available (hoja devuelve false sin aplicar NOT)','false',$r1,$r1b);
    // actividad previa
    $c7 = mkcourse($tag,'prev'); $GEN->enrol_user($u6->id,$c7->id,'student');
    $P7 = mkpage($c7); $Q7 = mkpage($c7,['completion'=>2,'completionview'=>1]); $F7 = mkpage($c7,['completion'=>2,'completionview'=>1]);
    setav($c7->id,$F7->cmid,J('&',[jcomp(-1,1)],[true]));
    setstate($c7->id,$Q7->cmid,$u6->id,COMPLETION_INCOMPLETE); $a1 = avail($c7->id,$F7->cmid,$u6->id);
    setstate($c7->id,$Q7->cmid,$u6->id,COMPLETION_COMPLETE); $a2 = avail($c7->id,$F7->cmid,$u6->id);
    $c7b=mkcourse($tag,'prev2'); $GEN->enrol_user($u6->id,$c7b->id,'student');
    $P7b=mkpage($c7b); $F7b=mkpage($c7b,['completion'=>2,'completionview'=>1]);
    setav($c7b->id,$F7b->cmid,J('&',[jcomp(-1,1)],[true])); $a3 = avail($c7b->id,$F7b->cmid,$u6->id);
    T('TC-07b','"previa" (-1): [P sin seguimiento, Q automático, F]; Q INCOMPLETE => F available','false',$a1);
    T('TC-07c','idem Q COMPLETE => F available (la previa es Q, P se salta)','true',$a2);
    T('TC-07d','F es la primera actividad con seguimiento (P sin seguimiento antes) => no hay previa','false',$a3);
    // ---- TC-08 secciones
    $c8 = mkcourse($tag,'sect'); $GEN->enrol_user($u6->id,$c8->id,'student'); $GEN->enrol_user($tch->id,$c8->id,'editingteacher');
    $X8 = mkpage($c8,['section'=>1]); $V8 = mkpage($c8,['section'=>1]);
    $secid = $DB->get_field('course_sections','id',['course'=>$c8->id,'section'=>1]);
    $DB->set_field('course_sections','availability',json_encode(J('&',[jdate('>=',$FUT)],[true])),['id'=>$secid]); rebuild_course_cache($c8->id,true); reset_caches();
    $s1 = st($c8->id,$X8->cmid,$u6->id,$iX); $a8 = avail($c8->id,$X8->cmid,$u6->id);
    $mi = get_fast_modinfo($c8->id,$u6->id); $si = $mi->get_section_info(1);
    $t8 = st($c8->id,$X8->cmid,$tch->id);
    T('TC-08a','sección 1 con date>=T futuro; actividad X sin restricción propia: cm->available (alumno)','false',$a8);
    T('TC-08b','idem: X.uservisible/availableinfo propio (esperado: no visible y SIN motivo propio) y sección no visible con motivo','uservisible=false|info=[]|sec_uservisible=false|sec_info=true', 'uservisible='.B($mi->get_cm($X8->cmid)->uservisible)."|info=[$iX]|sec_uservisible=".B($si->uservisible).'|sec_info='.B(finfo($si->availableinfo,$c8->id)!==''), "estado de X medido con st(): $s1 (HIDDEN = sin motivo propio; el alumno ve la sección restringida)");
    T('TC-08b2','idem: la sección tiene availableinfo con motivo','true', B(finfo($si->availableinfo,$c8->id)!==''), 'secinfo='.finfo($si->availableinfo,$c8->id));
    T('TC-08c','docente (bypass) ve X','AVAILABLE',$t8);
    // actividad oculta con restricción incumplida
    $DB->set_field('course_sections','availability',null,['id'=>$secid]);
    setav($c8->id,$V8->cmid,J('&',[jdate('>=',$FUT)],[true])); set_coursemodule_visible($V8->cmid,0); rebuild_course_cache($c8->id,true); reset_caches();
    $v = st($c8->id,$V8->cmid,$u6->id,$iV);
    T('TC-08d','actividad visible=0 + restricción incumplida: estado alumno y sin texto de motivo','HIDDEN|info=[]',"$v|info=[$iV]");
    // ---- TC-09 límites de fecha
    $p = $pg(); $T = $now + 3*3600;
    setav($c->id,$p->cmid,J('&',[jdate('>=',$T)],[true])); $p2=$pg(); setav($c->id,$p2->cmid,J('&',[jdate('<',$T)],[true]));
    $res=[]; foreach ([$T,$T-1] as $tt) { tnow($tt); $res[] = avail($c->id,$p->cmid,$u6->id); $res[] = avail($c->id,$p2->cmid,$u6->id); } tnow(0);
    T('TC-09a','date>=T: now==T; date<T: now==T; date>=T: now==T-1; date<T: now==T-1','true; false; false; true',$res);
    // texto "hasta" a medianoche local
    $u9 = uget('perm_s9',['timezone'=>'UTC']); $GEN->enrol_user($u9->id,$c->id,'student');
        $mid = usergetmidnight($now+5*86400); // medianoche en la zona del usuario que consulta ($USER=admin)
    $p3=$pg(); setav($c->id,$p3->cmid,J('&',[jdate('<',$mid)],[true])); $p4=$pg(); setav($c->id,$p4->cmid,J('&',[jdate('>=',$mid)],[true]));
    tnow($mid+3600); st($c->id,$p3->cmid,$u9->id,$ihasta); tnow($mid-3600); st($c->id,$p4->cmid,$u9->id,$idesde); tnow(0);
    $dmid = userdate($mid,'%e %B %Y'); $dprev = userdate($mid-86400,'%e %B %Y'); $dmid=trim($dmid); $dprev=trim($dprev);
    T('TC-09b','date< T a medianoche (zona del usuario que consulta): texto "until" muestra el día anterior','prev', (strpos($ihasta,$dprev)!==false && strpos($ihasta,$dmid)===false)?'prev':"otro: $ihasta (mid=$dmid prev=$dprev)");
    T('TC-09c','date>= T a medianoche: texto "from" muestra el mismo día','same', (strpos($idesde,$dmid)!==false)?'same':"otro: $idesde (mid=$dmid)");
    // ---- TC-10 perfil
    $u10p = uget('perm_s10'); $GEN->enrol_user($u10p->id,$c->id,'student');
    $prof = function($op,$v,$field,$value) use ($c,$u10p,$DB,$pg) { $DB->set_field('user',$field,$value,['id'=>$u10p->id]); $p=$pg(); setav($c->id,$p->cmid,J('&',[jprof($field,$op,$v)],[true])); return [avail($c->id,$p->cmid,$u10p->id),$p]; };
    [$r,]=$prof('isempty',null,'city','0');                   T('TC-10a','profile isempty con city="0"','true',$r);
    [$r,]=$prof('doesnotcontain','','city','Cali');           T('TC-10b','profile doesnotcontain v="" ','true',$r);
    [$r,$pc]=$prof('contains','Bogota','city','bogota');      T('TC-10c','profile contains "Bogota" con valor "bogota" (camino PHP)','false',$r);
    reset_caches(); $mi=get_fast_modinfo($c->id,0); $im = new info_module($mi->get_cm($pc->cmid));
    $us = [$u10p->id=>$DB->get_record('user',['id'=>$u10p->id])]; $fl = $im->filter_user_list($us);
    T('TC-10d','idem camino SQL (filter_user_list) con "bogota": la nota original decía LIKE insensible','true (LIKE insensible)', isset($fl[$u10p->id])?'true (LIKE insensible)':'false (sql_like casesensitive=true por defecto)');
    $DB->set_field('user','city','',['id'=>$u10p->id]);
    $p=$pg(); setav($c->id,$p->cmid,J('!|',[jprof('city','isequalto','Bogota')],[true]));
    $mi=get_fast_modinfo($c->id,$u10p->id); // campo "inexistente"
    $pj=$pg(); setav($c->id,$pj->cmid,J('!|',[['type'=>'profile','cf'=>'noexiste','op'=>'isequalto','v'=>'x']],[true]));
    $rn = avail($c->id,$pj->cmid,$u10p->id);
    $pj2=$pg(); setav($c->id,$pj2->cmid,J('&',[['type'=>'profile','cf'=>'noexiste','op'=>'isequalto','v'=>'x']],[true]));
    $rn2 = avail($c->id,$pj2->cmid,$u10p->id);
    T('TC-10e','profile campo personalizado inexistente: normal; bajo NOT','false; true',[$rn2,$rn]);
    // invitado
    $guest = guest_user(); $pj3=$pg(); setav($c->id,$pj3->cmid,J('&',[jprof('city','isempty',null)],[true]));
    $rg = avail($c->id,$pj3->cmid,$guest->id); $pj4=$pg(); setav($c->id,$pj4->cmid,J('!|',[jprof('city','isempty',null)],[true])); $rg2 = avail($c->id,$pj4->cmid,$guest->id);
    T('TC-10f','profile isempty para invitado: normal; bajo NOT (la nota dice false; bajo NOT => true)','false; true',[$rg,$rg2]);
    // ---- TC-11 listados
    $p = $pg(); setav($c->id,$p->cmid,J('&',[jdate('>=',$FUT),jgrp($G->id)],[true,true]));
    $users = []; foreach ([$sIn,$sOut,$tch] as $u) { $users[$u->id] = $DB->get_record('user',['id'=>$u->id]); }
    reset_caches(); $mi=get_fast_modinfo($c->id,0); $im=new info_module($mi->get_cm($p->cmid)); $fl=$im->filter_user_list($users);
    $names = function($fl) use ($DB){ $n=array_map(fn($i)=>$DB->get_field('user','username',['id'=>$i]),array_keys($fl)); sort($n); return implode(',',$n); };
    T('TC-11a','lista AND [date>=T futuro, group G] sobre [sin (en G), sout, tch]','perm_sin,perm_tch',$names($fl));
    $p = $pg(); setav($c->id,$p->cmid,J('|',[jdate('>=',$FUT),jgrp($G->id)],true));
    reset_caches(); $mi=get_fast_modinfo($c->id,0); $im=new info_module($mi->get_cm($p->cmid)); $fl=$im->filter_user_list($users);
    T('TC-11b','lista OR [date>=T futuro, group G] (un hijo no restringe listas => todos)','perm_sin,perm_sout,perm_tch',$names($fl));

    // ---- extras de trampas
    $p = mkpage($c8); setav($c8->id,$p->cmid,J('&',[jdate('>=',$FUT)],[true]));
    $before = st($c8->id,$p->cmid,$tch->id);
    login($tch); role_switch(rid('student'), context_course::instance($c8->id)); reset_caches(); \course_modinfo::clear_instance_cache();
    $mi = get_fast_modinfo($c8->id); $cmx = $mi->get_cm($p->cmid); $sw = $cmx->uservisible; $swinfo = finfo($cmx->availableinfo,$c8->id);
    $USER->access['rsw'] = []; login($ADM);
    T('TC-X1','docente (ignoreavailability) con switch role a Student: antes del switch / durante el switch (uservisible)','AVAILABLE; false', $before.'; '.B($sw), "info durante switch='$swinfo'");
    $pa = mkpage($c8); $pb = mkpage($c8);
    setav($c8->id,$pa->cmid,J('&',[jcomp($pb->cmid,1)],[true])); setav($c8->id,$pb->cmid,J('&',[jcomp($pa->cmid,1)],[true]));
    T('TC-X2','ciclo A requiere B y B requiere A (escrito directo en BD; Moodle no valida): available A, B','false; false', [avail($c8->id,$pa->cmid,$u6->id), avail($c8->id,$pb->cmid,$u6->id)]);
    $e1=''; try { new \availability_date\condition((object)['type'=>'date','d'=>'>=','t'=>1.5]); $e1='sin excepción'; } catch (\Throwable $e) { $e1='exception'; }
    $e2=''; try { new \availability_grade\condition((object)['type'=>'grade','id'=>5,'min'=>'50']); $e2='sin excepción'; } catch (\Throwable $e) { $e2='exception'; }
    $e3=''; try { new \core_availability\tree(json_decode('{"op":"&","c":[],"showc":["x"]}')); $e3='sin excepción'; } catch (\Throwable $e) { $e3='exception'; }
    T('TC-X3','JSON laxo: t float; grade min string; showc no bool','exception; exception; exception',[$e1,$e2,$e3]);
    $ee=''; try { new \core_availability\tree(json_decode('{"op":"&","c":[{"type":"date","d":">=","t":"123"}],"showc":[true]}')); $ee='sin excepción'; } catch (\Throwable $e) { $ee='exception'; }
    T('TC-X3b','extra: t como string numérico "123"','exception',$ee);
    // grade ítem borrado bajo NOT y sin NOT
    $gdel = new grade_item(['courseid'=>$c->id,'itemtype'=>'manual','itemname'=>'del','grademin'=>0,'grademax'=>100],false); $gdel->insert(); $gid=$gdel->id; $gdel->delete('test');
    $pq=$pg(); setav($c->id,$pq->cmid,J('!&',[jgrade($gid,50,null)],true)); $pr=$pg(); setav($c->id,$pr->cmid,J('&',[jgrade($gid,50,null)],[true]));
    T('TC-X4','grade con ítem borrado: sin NOT; bajo !&','false; true',[avail($c->id,$pr->cmid,$u6->id),avail($c->id,$pq->cmid,$u6->id)]);
    $gq=$pg(); setav($c->id,$gq->cmid,J('!|',[jgrp(999999)],[true])); $gr=$pg(); setav($c->id,$gr->cmid,J('&',[jgrp(999999)],[true]));
    T('TC-X5','group con id inexistente: sin NOT; bajo !|','false; true',[avail($c->id,$gr->cmid,$u6->id),avail($c->id,$gq->cmid,$u6->id)]);
    // ---- TC-12 compuesta
    runB12($c,$G,$sIn,$sOut,$FUT);
    runB13($c);
    runB15($c);
}

// ---------- Parte B2 (finalización) ----------
function cst($courseid,$cmid,$userid) { // estado de finalización leído (get_data sin caché)
    reset_caches(); $cc = new completion_info(get_course($courseid)); $cm = get_coursemodule_from_id('',$cmid,$courseid,false,MUST_EXIST);
    $d = $cc->get_data($cm,false,$userid); return (int)$d->completionstate;
}
function cdata($courseid,$cmid,$userid) {
    reset_caches(); $cc = new completion_info(get_course($courseid)); $cm = get_coursemodule_from_id('',$cmid,$courseid,false,MUST_EXIST);
    return $cc->get_data($cm,false,$userid);
}
function viewit($courseid,$cmid,$userid) {
    $cc = new completion_info(get_course($courseid)); $cm = get_coursemodule_from_id('',$cmid,$courseid,false,MUST_EXIST); $cc->set_module_viewed($cm,$userid); reset_caches();
}
function grade_assign($courseid,$assignid,$userid,$raw) {
    global $DB;
    $r = grade_update('mod/assign',$courseid,'mod','assign',$assignid,0,['userid'=>$userid,'rawgrade'=>$raw],null); reset_caches(); return $r;
}
function mkassign($course,$o=[]) { global $GEN,$DB;
    $a = $GEN->create_module('assign', array_merge(['course'=>$course->id,'completion'=>2],$o));
    if (isset($o['gradepass'])) { $gi = grade_item::fetch(['itemtype'=>'mod','itemmodule'=>'assign','iteminstance'=>$a->id,'itemnumber'=>0]); $gi->gradepass=$o['gradepass']; $gi->update(); }
    return $a; }

function runB12($c,$G,$sIn,$sOut,$FUT) {
    global $DB,$GEN,$USER,$ADM;
    $A = mkpage($c,['completion'=>2,'completionview'=>1]);
    $Bm = mkpage($c,['completion'=>2,'completionview'=>1]);
    $C = mkpage($c,['completion'=>2,'completionview'=>1]);
    setav($c->id,$Bm->cmid,J('&',[jgrp($G->id),jcomp($A->cmid,1),jdate('>=',$FUT)],[false,true,true]));
    setav($c->id,$C->cmid,J('&',[jcomp($Bm->cmid,1)],[true]));
    tnow(0);
    $r1 = st($c->id,$Bm->cmid,$sOut->id);
    $r2 = st($c->id,$Bm->cmid,$sIn->id,$i2);
    T('TC-12-1','B: AND [group G (hide), completion A e=1, date>=T futuro]; S fuera de G','HIDDEN',$r1);
    T('TC-12-2','S en G, A=0, now<T: estado y motivos {finalización A, fecha}','LOCKED_VISIBLE|both',"$r2|".((stripos($i2,'complete')!==false&&stripos($i2,'after')!==false)?'both':"otro: $i2"),"info='$i2'");
    viewit($c->id,$A->cmid,$sIn->id);
    $a1 = cst($c->id,$A->cmid,$sIn->id); $r3 = st($c->id,$Bm->cmid,$sIn->id,$i3);
    T('TC-12-3','S ve A (set_module_viewed) => A=1; B sigue LOCKED con motivo solo fecha','1|LOCKED_VISIBLE|date-only',"$a1|$r3|".((stripos($i3,'complete')===false&&preg_match('/20\d\d/',$i3))?'date-only':"otro: $i3"),"info='$i3'");
    tnow($FUT+60); $r4 = st($c->id,$Bm->cmid,$sIn->id); 
    T('TC-12-4','now>=T => B AVAILABLE','AVAILABLE',$r4);
    $c0 = st($c->id,$C->cmid,$sIn->id);
    viewit($c->id,$Bm->cmid,$sIn->id); $b1 = cst($c->id,$Bm->cmid,$sIn->id); $c1 = st($c->id,$C->cmid,$sIn->id);
    T('TC-12-5','S ve B => B=1; C {completion B e=1}: antes LOCKED, después AVAILABLE','LOCKED_VISIBLE|1|AVAILABLE',"$c0|$b1|$c1");
    // override docente: A -> INCOMPLETE
    $cc = new completion_info(get_course($c->id)); $cmA = get_coursemodule_from_id('',$A->cmid,$c->id,false,MUST_EXIST);
    $err=''; try { $cc->update_state($cmA,COMPLETION_INCOMPLETE,$sIn->id,true); } catch (\Throwable $e) { $err=get_class($e).':'.$e->getMessage(); }
    reset_caches(); $a2 = cst($c->id,$A->cmid,$sIn->id); $r6 = st($c->id,$Bm->cmid,$sIn->id); $b2 = cst($c->id,$Bm->cmid,$sIn->id);
    T('TC-12-6','override docente A=INCOMPLETE: A; B estado; B conserva finalización (no recursiva)','0|LOCKED_VISIBLE|1',"$a2|$r6|$b2",$err);
    // ¿dependencia: tras override A, el alumno vuelve a ver A -> A completa de nuevo? (nota: "set_module_viewed" con override vigente)
    tnow(0);
}

function runB13($c) {
    global $DB,$GEN,$USER,$CFG;
    $c13 = mkcourse('LIVE_perm_'.date('His'),'compl');
    $u = uget('perm_s13'); $GEN->enrol_user($u->id,$c13->id,'student');
    $a = mkassign($c13,['completionview'=>1,'completionusegrade'=>1,'completionpassgrade'=>1,'gradepass'=>50]);
    $cm = $a->cmid; $cid = $c13->id;
    $s = [];
    $s[] = cst($cid,$cm,$u->id);
    viewit($cid,$cm,$u->id); $s[] = cst($cid,$cm,$u->id);
    grade_assign($cid,$a->id,$u->id,40); $s[] = cst($cid,$cm,$u->id);
    $d40 = cdata($cid,$cm,$u->id);
    T('TC-13-a','assign view+grade+passgrade(50): sin vista/nota; vista sin nota; vista + nota 40 (sin intervención manual)','0; 0; 3', [$s[0],$s[1],$s[2]], 'tras grade_update 40 estado='.$s[2]);
    grade_assign($cid,$a->id,$u->id,60); $s4 = cst($cid,$cm,$u->id);
    T('TC-13-b','nota 60 (recalificación)','2',$s4);
    grade_assign($cid,$a->id,$u->id,40); $s5 = cst($cid,$cm,$u->id);
    T('TC-13-c','nota vuelve a 40 desde PASS (sin estado bloqueado)','3',$s5);
    // ítem oculto
    $u2 = uget('perm_s13b'); $GEN->enrol_user($u2->id,$c13->id,'student');
    $a2 = mkassign($c13,['completionview'=>1,'completionusegrade'=>1,'completionpassgrade'=>1,'gradepass'=>50]);
    $gi = grade_item::fetch(['itemtype'=>'mod','itemmodule'=>'assign','iteminstance'=>$a2->id,'itemnumber'=>0]); $gi->set_hidden(1,false); 
    viewit($c13->id,$a2->cmid,$u2->id); grade_assign($cid,$a2->id,$u2->id,40); $h = cst($cid,$a2->cmid,$u2->id);
    T('TC-13-d','ítem de nota OCULTO, require_pass, nota 40','0',$h);
    // sin require_pass, gradepass visible
    $u3 = uget('perm_s13c'); $GEN->enrol_user($u3->id,$c13->id,'student');
    $a3 = mkassign($c13,['completionview'=>1,'completionusegrade'=>1,'gradepass'=>50]);
    viewit($cid,$a3->cmid,$u3->id); grade_assign($cid,$a3->id,$u3->id,40); $x3 = cst($cid,$a3->cmid,$u3->id);
    T('TC-13-e','SIN require_pass, gradepass=50 visible, nota 40 (la nota dice 3=FAIL)','3',$x3);
    // sin require_pass, sin gradepass
    $u4 = uget('perm_s13d'); $GEN->enrol_user($u4->id,$c13->id,'student');
    $a4 = mkassign($c13,['completionview'=>1,'completionusegrade'=>1]);
    viewit($cid,$a4->cmid,$u4->id); grade_assign($cid,$a4->id,$u4->id,10); $x4 = cst($cid,$a4->cmid,$u4->id);
    T('TC-13-f','extra: require_view+require_grade, sin gradepass, nota 10','1',$x4);
    // solo nota sin vista (view requerida)
    $u5 = uget('perm_s13e'); $GEN->enrol_user($u5->id,$c13->id,'student');
    $a5 = mkassign($c13,['completionview'=>1,'completionusegrade'=>1,'completionpassgrade'=>1,'gradepass'=>50]);
    grade_assign($cid,$a5->id,$u5->id,70); $x5 = cst($cid,$a5->cmid,$u5->id);
    T('TC-13-g','extra: nota 70 sin vista con require_view => INCOMPLETE (prioridad INCOMPLETE)','0',$x5);
    viewit($cid,$a5->cmid,$u5->id); $x5b = cst($cid,$a5->cmid,$u5->id);
    T('TC-13-h','extra: tras vista (nota ya 70) => PASS','2',$x5b);

    // ---- TC-14 override congelado
    $u6 = uget('perm_s14'); $GEN->enrol_user($u6->id,$c13->id,'student');
    $a6 = mkassign($c13,['completionview'=>0,'completionusegrade'=>1,'completionpassgrade'=>1,'gradepass'=>50]);
    $cc = new completion_info($c13); $cmo = get_coursemodule_from_id('',$a6->cmid,$cid,false,MUST_EXIST);
    $cc->update_state($cmo,COMPLETION_COMPLETE,$u6->id,true); $o1 = cdata($cid,$a6->cmid,$u6->id);
    grade_assign($cid,$a6->id,$u6->id,0); $o2 = cdata($cid,$a6->cmid,$u6->id);
    T('TC-14a','override->COMPLETE (overrideby=admin); llega nota 0 (reqiere pass 50): estado','1 (overrideby='.$GLOBALS['ADM']->id.')', $o2->completionstate.' (overrideby='.$o2->overrideby.')', 'tras override: estado '.$o1->completionstate.' overrideby='.$o1->overrideby);
    $cc->update_state($cmo,COMPLETION_INCOMPLETE,$u6->id,true); $o3 = cdata($cid,$a6->cmid,$u6->id);
    grade_assign($cid,$a6->id,$u6->id,60); $o4 = cdata($cid,$a6->cmid,$u6->id);
    T('TC-14b','override->INCOMPLETE; llega nota válida 60: se recalcula','0 -> 2', $o3->completionstate.' -> '.$o4->completionstate, 'overrideby tras override incompleto='.$o3->overrideby);
    // sin permiso: alumno intenta override
    $stu = \core_user::get_user($u6->id); \core\session\manager::set_user($stu); reset_caches();
    $e=''; try { $cc->update_state($cmo,COMPLETION_COMPLETE,$u6->id,true); } catch (\Throwable $ex) { $e = get_class($ex).' '.$ex->getMessage(); }
    \core\session\manager::set_user($GLOBALS['ADM']); reset_caches();
    T('TC-14c','override sin capability moodle/course:overridecompletion (alumno)','exception', $e!==''?'exception':'sin excepción', $e);
    // manual: modo manual fija directamente
    $pm = mkpage($c13,['completion'=>1]); $cmm = get_coursemodule_from_id('',$pm->cmid,$cid,false,MUST_EXIST);
    $cc->update_state($cmm,COMPLETION_COMPLETE,$u6->id); $m1 = cst($cid,$pm->cmid,$u6->id);
    T('TC-14d','extra: modo manual update_state(COMPLETE) como admin para otro usuario sin override','1',$m1);

    // override congelado con vista
    $u9 = uget('perm_s14d'); $GEN->enrol_user($u9->id,$c13->id,'student');
    $pv = mkpage($c13,['completion'=>2,'completionview'=>1]); $cmv = get_coursemodule_from_id('',$pv->cmid,$cid,false,MUST_EXIST);
    $cc->update_state($cmv,COMPLETION_COMPLETE,$u9->id,true); $v1 = cst($cid,$pv->cmid,$u9->id);
    $cc->update_state($cmv,COMPLETION_UNKNOWN,$u9->id); $v2 = cst($cid,$pv->cmid,$u9->id);
    $cc->update_state($cmv,COMPLETION_INCOMPLETE,$u9->id,true); $v3 = cst($cid,$pv->cmid,$u9->id);
    viewit($cid,$pv->cmid,$u9->id); $v4 = cst($cid,$pv->cmid,$u9->id);
    T('TC-14g','automático+vista: override COMPLETE; recálculo normal (UNKNOWN) ignorado; override INCOMPLETE; luego vista recalcula','1 | 1 | 0 | 1',"$v1 | $v2 | $v3 | $v4");
    // possibleresult / cortocircuito: pista incorrecta
    $u7 = uget('perm_s14b'); $GEN->enrol_user($u7->id,$c13->id,'student');
    $a7 = mkassign($c13,['completionview'=>0,'completionusegrade'=>1]); $cm7 = get_coursemodule_from_id('',$a7->cmid,$cid,false,MUST_EXIST);
    grade_assign($cid,$a7->id,$u7->id,10); $z1 = cst($cid,$a7->cmid,$u7->id);
    $DB->delete_records('grade_grades_history',['itemid'=>0]); // no-op
    $gi7 = grade_item::fetch(['itemtype'=>'mod','itemmodule'=>'assign','iteminstance'=>$a7->id,'itemnumber'=>0]);
    $DB->delete_records('grade_grades',['itemid'=>$gi7->id,'userid'=>$u7->id]); reset_caches();
    $cc->update_state($cm7,COMPLETION_INCOMPLETE,$u7->id); $z2 = cst($cid,$a7->cmid,$u7->id);
    $cc->update_state($cm7,COMPLETION_UNKNOWN,$u7->id); $z3 = cst($cid,$a7->cmid,$u7->id);
    T('TC-14e','extra: nota completada=1; se borra grade_grades por SQL; update_state(INCOMPLETE hint) (hint==estado final no cortocircuita porque state actual=1): luego UNKNOWN','1 | 0 | 0',"$z1 | $z2 | $z3");
    // bulk: internal_set_data con isbulk no dispara evento
    $u8 = uget('perm_s14c'); $GEN->enrol_user($u8->id,$c13->id,'student');
    $cmx = get_coursemodule_from_id('',$pm->cmid,$cid,false,MUST_EXIST);
    $cntq = fn()=>$DB->count_records('logstore_standard_log',['eventname'=>'\core\event\course_module_completion_updated','userid'=>0]) + $DB->count_records_select('logstore_standard_log',"eventname=? AND relateduserid=?",['\core\event\course_module_completion_updated',$u8->id]);
    get_log_manager()->dispose(); $n0=$cntq(); $d=$cc->get_data($cmx,false,$u8->id); $d->completionstate=COMPLETION_COMPLETE; $d->timemodified=time(); $cc->internal_set_data($cmx,$d,true); get_log_manager()->dispose(); $n1=$cntq();
    $d=$cc->get_data($cmx,false,$u8->id); $d->completionstate=COMPLETION_INCOMPLETE; $cc->internal_set_data($cmx,$d,false); get_log_manager()->dispose(); $n2=$cntq();
    T('TC-14f','isbulkupdate=true no dispara course_module_completion_updated; isbulk=false sí (eventos en logstore para el usuario)','0; 1', ($n1-$n0).'; '.($n2-$n1), 'logstore estándar habilitado?');
}

function runB15($c) {
    global $DB,$GEN,$ADM;
    $tag='LIVE_perm_'.date('His'); $c15 = mkcourse($tag,'ccomp'); $cid=$c15->id;
    $u = uget('perm_s15'); $GEN->enrol_user($u->id,$cid,'student');
    $A = mkassign($c15,['completionview'=>0,'completionusegrade'=>1,'gradepass'=>50]);                       // A sin require_pass
    $B = mkassign($c15,['completionview'=>0,'completionusegrade'=>1,'completionpassgrade'=>1,'gradepass'=>50]); // B con require_pass
    // criterios
    $d = (object)['id'=>$cid,'criteria_activity'=>[$A->cmid=>1,$B->cmid=>1]]; (new completion_criteria_activity())->update_config($d);
    $d = (object)['id'=>$cid,'criteria_grade'=>1,'criteria_grade_value'=>'70']; (new completion_criteria_grade())->update_config($d);
    $agg = new completion_aggregation(['course'=>$cid,'criteriatype'=>COMPLETION_CRITERIA_TYPE_ACTIVITY]); $agg->setMethod(COMPLETION_AGGREGATION_ANY); $agg->save();
    $agg0 = new completion_aggregation(['course'=>$cid,'criteriatype'=>null]); $agg0->setMethod(COMPLETION_AGGREGATION_ALL); $agg0->save();
    $info = new completion_info(get_course($cid));
    $cmpl = new completion_completion(['course'=>$cid,'userid'=>$u->id]); $cmpl->mark_enrolled();
    $ccrow = fn()=>$DB->get_record('course_completions',['course'=>$cid,'userid'=>$u->id]);
    $run = function() use ($cid,$u,$ccrow,$DB) { // simula tick de cron para este usuario
        $row = $ccrow(); if (!$row) { return null; }
        foreach ($DB->get_records('course_completion_criteria',['course'=>$cid,'criteriatype'=>COMPLETION_CRITERIA_TYPE_GRADE]) as $cr) {
            if ($DB->record_exists('course_completion_crit_compl',['criteriaid'=>$cr->id,'userid'=>$u->id])) { continue; } $crit = completion_criteria::factory((array)$cr); $cc = new completion_criteria_completion(['course'=>$cid,'userid'=>$u->id,'criteriaid'=>$cr->id],false); $crit->review($cc,true,false); }
        $row = $ccrow(); aggregate_completions($row->id); return $ccrow(); };
    $acrit = fn($cmid)=>$DB->get_record('course_completion_criteria',['course'=>$cid,'moduleinstance'=>$cmid]);
    $crit_done = fn($crid)=>(bool)$DB->get_record_select('course_completion_crit_compl','criteriaid=? AND userid=? AND timecompleted IS NOT NULL',[$crid,$u->id]);
    // paso 1: A FAIL (nota 40) ; B FAIL
    grade_assign($cid,$A->id,$u->id,40); grade_assign($cid,$B->id,$u->id,40);
    $sa = cst($cid,$A->cmid,$u->id); $sb = cst($cid,$B->cmid,$u->id);
    $ca = $crit_done($acrit($A->cmid)->id); $cb = $crit_done($acrit($B->cmid)->id);
    T('TC-15-1','A (sin require_pass) y B (require_pass) con nota 40: estados; criterios ACTIVITY(A), ACTIVITY(B) cumplidos','3,3|true,false',"$sa,$sb|".B($ca).','.B($cb));
    // paso 2: nota de curso 65 -> no completo
    $gc = grade_item::fetch_course_item($cid); $gc->grademax=100; $gc->update();
    $gi = $gc; $gi->update_final_grade($u->id,65,'test');
    grade_regrade_final_grades($cid); $cg = grade_get_course_grade($u->id,$cid)->grade;
    $row = $run();
    T('TC-15-2','nota de curso '.$cg.' (<70): ANY(activity)=true AND grade=false => curso NO completo','null',$row->timecompleted===null?'null':$row->timecompleted);
    // paso 3: nota 70 -> completo
    $gi->update_final_grade($u->id,70,'test'); grade_regrade_final_grades($cid); $cg2 = grade_get_course_grade($u->id,$cid)->grade;
    $row = $run(); $t1 = $row->timecompleted;
    $tmax = $DB->get_field_sql("SELECT MAX(timecompleted) FROM {course_completion_crit_compl} WHERE course=? AND userid=?",[$cid,$u->id]);
    T('TC-15-3','nota de curso '.$cg2.' => completa; completed_at = max(timecompleted de criterios)','true|true',B($t1!==null).'|'.B($t1!==null&&(int)$t1===(int)$tmax),"timecompleted=$t1 maxcrit=$tmax");
    get_log_manager()->dispose(); $nev = $DB->count_records('logstore_standard_log',['eventname'=>'\\core\\event\\course_completed','relateduserid'=>$u->id,'courseid'=>$cid]);
    T('TC-15-3b','evento course_completed emitido una sola vez para (usuario, curso) tras 2 agregaciones','1',$nev);
    // paso 4: monotonía
    $gi->update_final_grade($u->id,50,'test'); grade_regrade_final_grades($cid);
    $cmA = get_coursemodule_from_id('',$A->cmid,$cid,false,MUST_EXIST);
    $info->update_state($cmA,COMPLETION_INCOMPLETE,$u->id,true); reset_caches();
    $row = $run();
    get_log_manager()->dispose(); $nev2 = $DB->count_records('logstore_standard_log',['eventname'=>'\\core\\event\\course_completed','relateduserid'=>$u->id,'courseid'=>$cid]);
    T('TC-15-4b','tras bajar nota/override y re-agregar: sigue 1 solo evento course_completed','1',$nev2);
    T('TC-15-4','nota baja a 50 y A forzado a INCOMPLETE: el curso permanece completado','true',B($row->timecompleted!==null));
    // paso 5: criterio COURSE (prerrequisito)
    $pre = mkcourse($tag,'prereq'); $GEN->enrol_user($u->id,$pre->id,'student');
    $c5 = mkcourse($tag,'ccomp2'); $GEN->enrol_user($u->id,$c5->id,'student');
    $d = (object)['id'=>$c5->id,'criteria_course'=>[$pre->id]]; (new completion_criteria_course())->update_config($d);
    $pc = new completion_completion(['course'=>$pre->id,'userid'=>$u->id]); $pc->mark_enrolled(); $pc->mark_complete(time()-86400);
    $pcc = $DB->get_record('course_completions',['course'=>$pre->id,'userid'=>$u->id]);
    // el cron del criterio course revisa: usamos review
    $cr = $DB->get_record('course_completion_criteria',['course'=>$c5->id,'criteriatype'=>COMPLETION_CRITERIA_TYPE_COURSE]);
    $crit = completion_criteria::factory((array)$cr); (new completion_completion(['course'=>$c5->id,'userid'=>$u->id]))->mark_enrolled();
    // camino cron (completion_regular_task => completion_criteria_course::cron())
    $crit->cron();
    $tc = $DB->get_field('course_completion_crit_compl','timecompleted',['criteriaid'=>$cr->id,'userid'=>$u->id]);
    T('TC-15-5','criterio COURSE (prerrequisito completado hace 1 día), camino cron: crit.timecompleted = fecha del prerrequisito','true',B($tc!==false && $tc!==null && abs($tc-$pcc->timecompleted)<=2),"crit.timecompleted=$tc prereq.timecompleted={$pcc->timecompleted}");
    // camino review() (revisión puntual del criterio): usa now
    $c6 = mkcourse($tag,'ccomp3'); $GEN->enrol_user($u->id,$c6->id,'student');
    $d = (object)['id'=>$c6->id,'criteria_course'=>[$pre->id]]; (new completion_criteria_course())->update_config($d);
    $cr6 = $DB->get_record('course_completion_criteria',['course'=>$c6->id,'criteriatype'=>COMPLETION_CRITERIA_TYPE_COURSE]); (new completion_completion(['course'=>$c6->id,'userid'=>$u->id]))->mark_enrolled();
    $crit6 = completion_criteria::factory((array)$cr6); $cc6 = new completion_criteria_completion(['course'=>$c6->id,'userid'=>$u->id,'criteriaid'=>$cr6->id],false); $crit6->review($cc6,true);
    $tc6 = $DB->get_field('course_completion_crit_compl','timecompleted',['criteriaid'=>$cr6->id,'userid'=>$u->id]);
    T('TC-15-5b','extra: mismo prerrequisito por el camino review() on-demand: timecompleted = now (no la fecha D)','now',abs($tc6-time())<=5?'now':'otro',"crit.timecompleted=$tc6");
}

// ---------- ejecución ----------
$which = $argv[1] ?? 'all';
if ($which === 'A' || $which === 'all') { runA(); }
if ($which === 'B' || $which === 'all') { runB(); }
$out = getenv('RESULTS_JSON') ?: (sys_get_temp_dir().'/validacion_permisos_results_'.$which.'.json');
file_put_contents($out, json_encode($GLOBALS['RESULTS'], JSON_PRETTY_PRINT|JSON_UNESCAPED_UNICODE));
$ok = count(array_filter($GLOBALS['RESULTS'], fn($r)=>$r['ok']==='OK'));
echo "TOTAL ".count($GLOBALS['RESULTS'])." OK $ok  (json: $out)\n";
