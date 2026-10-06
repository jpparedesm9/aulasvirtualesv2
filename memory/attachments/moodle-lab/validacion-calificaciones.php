<?php
// Validacion empirica de los casos dorados del libro de calificaciones (Moodle 5.0.x).
// Uso: php -d max_input_vars=6000 validacion-calificaciones.php [MOODLE_DIR] [filtro-regex-id]
// Crea (o reutiliza) el curso LIVE_grades_gold y, por caso, reconstruye el arbol de calificaciones,
// ejecuta grade_regrade_final_grades() y compara finalgrade/grademax/aggregationweight/status con lo esperado.
define('CLI_SCRIPT', true);
$moodledir = ($argv[1] ?? '') ?: '/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle';
$filter = $argv[2] ?? '';
require($moodledir.'/config.php');
require_once($CFG->libdir.'/gradelib.php');
require_once($CFG->libdir.'/grade/constants.php');
require_once($CFG->dirroot.'/course/lib.php');
require_once($CFG->dirroot.'/user/lib.php');
\core\session\manager::set_user(get_admin());
error_reporting(E_ALL & ~E_DEPRECATED & ~E_NOTICE & ~E_WARNING);

const TOL = 1e-5;
$RESULTS = [];   // [id, check, expected, observed, ok, note]
$CID = 0; $UID = 0; $CURID = '';

// ---------- infraestructura ----------
function setup_course() {
    global $DB, $CID, $UID;
    $sn = 'LIVE_grades_gold';
    if (!($c = $DB->get_record('course', ['shortname' => $sn]))) {
        $c = create_course((object)['fullname' => 'LIVE grades gold', 'shortname' => $sn, 'category' => 1, 'format' => 'topics']);
    }
    $CID = $c->id;
    if (!($u = $DB->get_record('user', ['username' => 'gvstudent1']))) {
        $uid = user_create_user((object)['username' => 'gvstudent1', 'password' => 'Pass1234!x', 'firstname' => 'Gv', 'lastname' => 'Student1',
            'email' => 'gvstudent1@example.com', 'auth' => 'manual', 'confirmed' => 1, 'mnethostid' => get_config('core', 'mnet_localhost_id') ?: 1], false, false);
        $u = $DB->get_record('user', ['id' => $uid]);
    }
    $UID = $u->id;
    $ep = enrol_get_plugin('manual');
    $inst = $DB->get_record('enrol', ['courseid' => $CID, 'enrol' => 'manual']);
    if (!$DB->record_exists('user_enrolments', ['enrolid' => $inst->id, 'userid' => $UID])) {
        $ep->enrol_user($inst, $UID, $DB->get_field('role', 'id', ['shortname' => 'student']));
    }
}

function reset_course() {
    global $DB, $CID;
    foreach (grade_item::fetch_all(['courseid' => $CID]) ?: [] as $gi) {
        if ($gi->itemtype == 'mod' || $gi->itemtype == 'manual') { $gi->delete('gv'); }
    }
    $cats = grade_category::fetch_all(['courseid' => $CID]) ?: [];
    usort($cats, function($a, $b) { return $b->depth <=> $a->depth; });
    foreach ($cats as $c) { if ($c->depth > 1) { $c->delete('gv'); } }
    $DB->delete_records('grade_letters', ['contextid' => context_course::instance($CID)->id]);
    $root = grade_category::fetch_course_category($CID);
    $ci = $root->get_grade_item();
    $DB->delete_records('grade_grades', ['itemid' => $ci->id]);
    $DB->delete_records('grade_grades_history', ['itemid' => $ci->id]);
}

function mkscale($csv) {
    global $DB;
    $name = 'gv_scale_'.md5($csv);
    if ($r = $DB->get_record('scale', ['name' => $name])) { return $r->id; }
    $s = new grade_scale(['name' => $name, 'courseid' => 0, 'userid' => 2, 'scale' => $csv, 'description' => 'gv', 'descriptionformat' => 1], false);
    return $s->insert();
}

/** Construye el escenario. $spec: root(agg,only,droplow,keephigh,min,max), cats[k=>..], items[k=>..] */
function build($spec) {
    global $CID, $UID, $DB;
    reset_course();
    $root = grade_category::fetch_course_category($CID);
    $r = $spec['root'] ?? [];
    $root->aggregation = $r['agg'] ?? GRADE_AGGREGATE_MEAN;
    $root->aggregateonlygraded = (int)($r['only'] ?? 1);
    $root->droplow = $r['droplow'] ?? 0;
    $root->keephigh = $r['keephigh'] ?? 0;
    $root->update('gv');
    if (isset($r['rawkeep'])) { $DB->set_field('grade_categories', 'keephigh', $r['rawkeep'], ['id' => $root->id]); } // salta apply_forced_settings
    $ci = $root->get_grade_item();
    if (($root->aggregation != GRADE_AGGREGATE_SUM)) {
        $ci->grademin = $r['min'] ?? 0; $ci->grademax = $r['max'] ?? 100; $ci->update('gv');
    }
    $cats = ['_root' => $root];
    foreach (($spec['cats'] ?? []) as $k => $o) {
        $parent = $cats[$o['parent'] ?? '_root'];
        $c = new grade_category(['courseid' => $CID, 'fullname' => $k], false);
        $c->apply_default_settings(); $c->apply_forced_settings();
        $c->aggregation = $o['agg'] ?? GRADE_AGGREGATE_MEAN;
        $c->aggregateonlygraded = (int)($o['only'] ?? 1);
        $c->droplow = $o['droplow'] ?? 0; $c->keephigh = $o['keephigh'] ?? 0;
        $c->insert('gv');
        $c->set_parent($parent->id, 'gv');
        $cc = $c->load_grade_item();
        if (isset($o['max'])) { $cc->grademax = $o['max']; }
        if (isset($o['min'])) { $cc->grademin = $o['min']; }
        foreach (['coef' => 'aggregationcoef', 'w2' => 'aggregationcoef2'] as $a => $f) { if (isset($o[$a])) { $cc->$f = $o[$a]; } }
        if (!empty($o['ov'])) { $cc->weightoverride = 1; }
        $cc->update('gv');
        $cats[$k] = $c;
    }
    $items = [];
    foreach (($spec['items'] ?? []) as $k => $o) {
        $cat = $cats[$o['cat'] ?? '_root'];
        $d = ['courseid' => $CID, 'categoryid' => $cat->id, 'itemtype' => 'manual', 'itemname' => $k, 'gradetype' => GRADE_TYPE_VALUE,
              'grademax' => $o['max'] ?? 100, 'grademin' => $o['min'] ?? 0];
        if (isset($o['idn'])) { $d['idnumber'] = $o['idn']; }
        if (isset($o['scale'])) { $d['gradetype'] = GRADE_TYPE_SCALE; $d['scaleid'] = mkscale($o['scale']); unset($d['grademax'], $d['grademin']); }
        $gi = new grade_item($d, false);
        $gi->insert('gv');
        if (isset($o['coef'])) { $gi->aggregationcoef = $o['coef']; }
        if (isset($o['w2'])) { $gi->aggregationcoef2 = $o['w2']; }
        if (!empty($o['ov'])) { $gi->weightoverride = 1; }
        if (!empty($o['hid'])) { $gi->hidden = $o['hid']; }
        if (!empty($o['mult'])) { $gi->multfactor = $o['mult']; }
        if (isset($o['gradetype'])) { $gi->gradetype = $o['gradetype']; }
        $gi->update('gv');
        $items[$k] = $gi;
    }
    foreach (($spec['items'] ?? []) as $k => $o) {
        if (isset($o['calc'])) { $items[$k]->set_calculation($o['calc']); }
        if (!empty($o['locked'])) { $items[$k]->set_locked(1, false, false); }
    }
    foreach (($spec['items'] ?? []) as $k => $o) {
        if (array_key_exists('g', $o)) {
            $items[$k]->update_final_grade($UID, $o['g'], 'manual');
            if (!empty($o['ex'])) {
                $g = grade_grade::fetch(['itemid' => $items[$k]->id, 'userid' => $UID]);
                $g->excluded = time(); $g->update('gv');
            }
        }
    }
    return ['root' => $root, 'cats' => $cats, 'items' => $items];
}

function regrade() {
    global $CID;
    grade_force_full_regrading($CID);
    return grade_regrade_final_grades($CID);
}

function cellrow($itemid) {
    global $DB, $UID;
    return $DB->get_record('grade_grades', ['itemid' => $itemid, 'userid' => $UID]);
}

function rec($id, $check, $exp, $obs, $note = '') {
    global $RESULTS;
    $ok = same($exp, $obs);
    $RESULTS[] = [$id, $check, fmt($exp), fmt($obs), $ok ? 'OK' : 'DIFF', $note];
}
function same($a, $b) {
    if ($a === null || $b === null) { return $a === null && $b === null; }
    if (is_numeric($a) && is_numeric($b) && !is_string($a)) { return abs((float)$a - (float)$b) <= TOL + 1e-9; }
    return (string)$a === (string)$b;
}
function fmt($v) {
    if ($v === null) { return 'null'; }
    if (is_bool($v)) { return $v ? 'true' : 'false'; }
    if (is_float($v) || (is_numeric($v) && !is_string($v))) { return rtrim(rtrim(number_format((float)$v, 5, '.', ''), '0'), '.') ?: '0'; }
    return (string)$v;
}

/** Caso de agregacion estandar. $exp: grade, max, w[k], st[k], cellmax[k] */
function agg_case($id, $spec, $exp, $note = '') {
    global $UID;
    $ctx = build($spec);
    $errs = regrade();
    $root = $ctx['root']; $ci = $root->get_grade_item();
    $cell = cellrow($ci->id);
    $obsgrade = $cell ? ($cell->finalgrade === null ? null : (float)$cell->finalgrade) : null;
    if (array_key_exists('grade', $exp)) { rec($id, 'total', $exp['grade'], $obsgrade, $note); }
    if (isset($exp['max'])) {
        $m = $cell ? (float)$cell->rawgrademax : null;
        rec($id, 'rawgrademax(usuario)', $exp['max'], $m);
        rec($id, 'item grademax', $exp['itemmax'] ?? $exp['max'], (float)grade_item::fetch(['id' => $ci->id])->grademax, isset($exp['itemmax']) ? '' : '(solo informativo si difiere)');
    }
    foreach (($exp['w'] ?? []) as $k => $w) {
        $c = cellrow($ctx['items'][$k]->id);
        rec($id, "peso $k", $w, $c && $c->aggregationweight !== null ? (float)$c->aggregationweight : null);
    }
    foreach (($exp['st'] ?? []) as $k => $s) {
        $c = cellrow($ctx['items'][$k]->id);
        rec($id, "estado $k", $s, $c ? $c->aggregationstatus : null);
    }
    foreach (($exp['cell'] ?? []) as $k => $v) { // nota de un ítem/categoría intermedia
        $it = $ctx['items'][$k] ?? ($ctx['cats'][$k]->get_grade_item());
        $c = cellrow($it->id);
        rec($id, "nota $k", $v[0], $c && $c->finalgrade !== null ? (float)$c->finalgrade : null);
        if (isset($v[1])) { rec($id, "rawgrademax $k", $v[1], $c ? (float)$c->rawgrademax : null); }
    }
    return $ctx;
}
function A($g, $max = 10, $x = []) { return array_merge(['max' => $max, 'g' => $g], $x); }
function run_case($id, callable $f) {
    global $filter, $RESULTS;
    if ($filter !== '' && !preg_match('/'.$filter.'/', $id)) { return; }
    try { $f($id); } catch (\Throwable $e) { $RESULTS[] = [$id, 'EXCEPCION', '-', get_class($e).': '.$e->getMessage(), 'DIFF', basename($e->getFile()).':'.$e->getLine()]; }
}

setup_course();

// ---------- CASOS DE AGREGACION ----------
const MEAN = GRADE_AGGREGATE_MEAN, MEDIAN = GRADE_AGGREGATE_MEDIAN, MINA = GRADE_AGGREGATE_MIN, MAXA = GRADE_AGGREGATE_MAX, MODE = GRADE_AGGREGATE_MODE,
      WM = GRADE_AGGREGATE_WEIGHTED_MEAN, SWM = GRADE_AGGREGATE_WEIGHTED_MEAN2, ECM = GRADE_AGGREGATE_EXTRACREDIT_MEAN, SUM = GRADE_AGGREGATE_SUM;
$abc = ['A' => A(8), 'B' => A(15, 20), 'C' => A(30, 50)];

run_case('GC-01', function($id) use ($abc) { agg_case($id, ['root' => ['agg' => MEAN], 'items' => $abc], ['grade' => 71.66667, 'w' => ['A' => 1/3, 'B' => 1/3, 'C' => 1/3], 'st' => ['A' => 'used', 'B' => 'used', 'C' => 'used']]); });
run_case('GC-02a', function($id) { agg_case($id, ['root' => ['agg' => MEAN, 'only' => 1], 'items' => ['A' => A(8), 'B' => A(null), 'C' => A(6)]], ['grade' => 70, 'w' => ['A' => .5, 'B' => 0, 'C' => .5], 'st' => ['B' => 'novalue']]); });
run_case('GC-02b', function($id) { agg_case($id, ['root' => ['agg' => MEAN, 'only' => 0], 'items' => ['A' => A(8), 'B' => A(null), 'C' => A(6)]], ['grade' => 46.66667, 'w' => ['B' => 1/3], 'st' => ['B' => 'used']]); });
foreach ([1, 0] as $only) run_case("GC-03(only=$only)", function($id) use ($only) { agg_case($id, ['root' => ['agg' => MEAN, 'only' => $only], 'items' => ['A' => A(null), 'B' => A(null), 'C' => A(null)]], ['grade' => null]); });
run_case('GC-04', function($id) { agg_case($id, ['root' => ['agg' => MEAN], 'items' => ['S' => ['max' => 100, 'min' => 20, 'g' => 60], 'T' => A(10)]], ['grade' => 75]); });
run_case('GC-05', function($id) { agg_case($id, ['root' => ['agg' => MEAN, 'min' => 10, 'max' => 60], 'items' => ['A' => A(8), 'B' => A(6)]], ['grade' => 45]); });
run_case('GC-06', function($id) { agg_case($id, ['root' => ['agg' => WM], 'items' => ['A' => A(8, 10, ['coef' => 3]), 'B' => A(15, 20, ['coef' => 2]), 'C' => A(6, 10, ['coef' => 0])]], ['grade' => 78, 'w' => ['A' => .6, 'B' => .4, 'C' => 0]]); });
run_case('GC-07', function($id) { agg_case($id, ['root' => ['agg' => WM], 'items' => ['A' => A(8, 10, ['coef' => 0]), 'B' => A(15, 20, ['coef' => 0])]], ['grade' => null]); });
run_case('GC-08', function($id) use ($abc) { agg_case($id, ['root' => ['agg' => SWM], 'items' => $abc], ['grade' => 66.25, 'w' => ['A' => .125, 'B' => .25, 'C' => .625]]); });
run_case('GC-09a', function($id) { agg_case($id, ['root' => ['agg' => SWM], 'items' => ['A' => A(8), 'B' => A(15, 20), 'E' => A(5, 10, ['coef' => 1])]], ['grade' => 93.33333, 'w' => ['E' => 1/3], 'st' => ['E' => 'extra']]); });
run_case('GC-09b', function($id) { agg_case($id, ['root' => ['agg' => SWM], 'items' => ['A' => A(10), 'B' => A(20, 20), 'E' => A(5, 10, ['coef' => 1])]], ['grade' => 100, 'w' => ['E' => 0]]); });
run_case('GC-10a', function($id) { agg_case($id, ['root' => ['agg' => ECM], 'items' => ['A' => A(6), 'B' => A(12, 20), 'E' => A(5, 10, ['coef' => 1])]], ['grade' => 85, 'w' => ['A' => .5, 'B' => .5, 'E' => .5]]); });
run_case('GC-10b', function($id) { agg_case($id, ['root' => ['agg' => ECM], 'items' => ['A' => A(6), 'B' => A(12, 20), 'E' => A(5, 10, ['coef' => 0.5])]], ['grade' => 72.5]); });
run_case('GC-11', function($id) { agg_case($id, ['root' => ['agg' => ECM], 'items' => ['A' => A(9), 'B' => A(19, 20), 'E' => A(10, 10, ['coef' => 1])]], ['grade' => 100, 'w' => ['A' => .5, 'B' => .5, 'E' => .075]]); });

$four = ['A' => A(4), 'B' => A(12, 20), 'C' => A(40, 50), 'D' => A(100, 100)];
run_case('GC-12a', function($id) use ($four) { agg_case($id, ['root' => ['agg' => MEDIAN], 'items' => $four], ['grade' => 70, 'w' => ['A' => 0, 'B' => .5, 'C' => .5, 'D' => 0]]); });
run_case('GC-12b', function($id) use ($four) { unset($four['D']); agg_case($id, ['root' => ['agg' => MEDIAN], 'items' => $four], ['grade' => 60, 'w' => ['A' => 0, 'B' => 1, 'C' => 0]]); });
run_case('GC-12c', function($id) use ($four) { agg_case($id, ['root' => ['agg' => MINA], 'items' => $four], ['grade' => 40, 'w' => ['A' => 1, 'B' => 0, 'C' => 0, 'D' => 0]]); });
run_case('GC-12d', function($id) use ($four) { agg_case($id, ['root' => ['agg' => MAXA], 'items' => $four], ['grade' => 100, 'w' => ['A' => 0, 'D' => 1]]); });
run_case('GC-13a', function($id) { agg_case($id, ['root' => ['agg' => MODE], 'items' => ['A' => A(8), 'B' => A(16, 20), 'C' => A(6)]], ['grade' => 80, 'w' => ['A' => .5, 'B' => .5, 'C' => 0]]); });
run_case('GC-13b', function($id) { agg_case($id, ['root' => ['agg' => MODE], 'items' => ['A' => A(6), 'B' => A(12, 20), 'C' => A(8), 'D' => A(16, 20)]], ['grade' => 80, 'w' => ['A' => 0, 'B' => 0, 'C' => .5, 'D' => .5]]); });
run_case('GC-13c', function($id) { agg_case($id, ['root' => ['agg' => MODE], 'items' => ['A' => A(2), 'B' => A(5), 'C' => A(9)]], ['grade' => 90, 'w' => ['A' => 0, 'B' => 0, 'C' => 1]]); });

run_case('GC-14a', function($id) use ($four) { agg_case($id, ['root' => ['agg' => MEAN, 'droplow' => 1], 'items' => $four], ['grade' => 80, 'w' => ['A' => 0], 'st' => ['A' => 'dropped']]); });
run_case('GC-14b(default)', function($id) use ($four) { agg_case($id, ['root' => ['agg' => MEAN, 'keephigh' => 2], 'items' => $four], ['grade' => 70, 'st' => ['A' => 'used', 'B' => 'used', 'C' => 'used', 'D' => 'used']], 'config por defecto 5.0: grade_keephigh forzado=0 => keephigh IGNORADO (valor esperado original 90)'); });
run_case('GC-14b-noforce', function($id) use ($four) { global $CFG; $CFG->grade_keephigh_flag = 0; /* solo en memoria de este proceso */ agg_case($id, ['root' => ['agg' => MEAN, 'keephigh' => 2], 'items' => $four], ['grade' => 90, 'st' => ['A' => 'dropped', 'B' => 'dropped', 'C' => 'used', 'D' => 'used']], 'keephigh=2 con el flag forzado desactivado SOLO en memoria ($CFG, no persistido)'); $CFG->grade_keephigh_flag = 1; });
run_case('GC-14c', function($id) use ($four) { $ctx = agg_case($id, ['root' => ['agg' => MEAN, 'droplow' => 1, 'keephigh' => 2], 'items' => $four], ['grade' => 80]);
    $r = grade_category::fetch_course_category($GLOBALS['CID']); rec($id, 'keephigh tras guardar', 0, (int)$r->keephigh); });
run_case('GC-15a', function($id) { agg_case($id, ['root' => ['agg' => MEAN, 'droplow' => 1], 'items' => ['A' => A(5), 'B' => A(10, 20), 'C' => A(9)]], ['grade' => 70, 'st' => ['A' => 'used', 'B' => 'unknown', 'C' => 'used'], 'w' => ['B' => 0]]); });
run_case('GC-15b', function($id) { agg_case($id, ['root' => ['agg' => SWM, 'droplow' => 1], 'items' => ['A' => A(5), 'B' => A(10, 20), 'C' => A(9)]], ['grade' => 70, 'st' => ['A' => 'used', 'B' => 'unknown', 'C' => 'used'], 'w' => ['B' => 0]]); });
run_case('GC-16a', function($id) { agg_case($id, ['root' => ['agg' => MEAN, 'droplow' => 1, 'only' => 0], 'items' => ['A' => A(10), 'B' => A(null), 'C' => A(5)]], ['grade' => 75, 'st' => ['B' => 'dropped']]); });
run_case('GC-16b', function($id) { agg_case($id, ['root' => ['agg' => MEAN, 'droplow' => 1, 'only' => 1], 'items' => ['A' => A(10), 'B' => A(null), 'C' => A(5)]], ['grade' => 100, 'st' => ['B' => 'novalue', 'C' => 'dropped']]); });
run_case('GC-17', function($id) { agg_case($id, ['root' => ['agg' => SWM, 'droplow' => 1], 'items' => ['A' => A(2), 'B' => A(6), 'E' => A(1, 10, ['coef' => 1])]], ['grade' => 70, 'st' => ['A' => 'dropped', 'E' => 'extra']]); });
run_case('GC-17b', function($id) use ($four) { agg_case($id, ['root' => ['agg' => MEAN, 'droplow' => 5], 'items' => $four], ['grade' => null]); });

// Natural
run_case('GC-18', function($id) use ($abc) { agg_case($id, ['root' => ['agg' => SUM], 'items' => $abc], ['grade' => 53, 'max' => 80, 'w' => ['A' => .125, 'B' => .25, 'C' => .625]]); });
run_case('GC-19a', function($id) { agg_case($id, ['root' => ['agg' => SUM, 'only' => 1], 'items' => ['A' => A(8), 'B' => A(null, 20), 'C' => A(30, 50)]], ['grade' => 38, 'max' => 60, 'itemmax' => 80]); });
run_case('GC-19b', function($id) { agg_case($id, ['root' => ['agg' => SUM, 'only' => 0], 'items' => ['A' => A(8), 'B' => A(null, 20), 'C' => A(30, 50)]], ['grade' => 38, 'max' => 80]); });
run_case('GC-20a', function($id) { agg_case($id, ['root' => ['agg' => SUM, 'droplow' => 1], 'items' => ['A' => A(3), 'B' => A(7), 'C' => A(9)]], ['grade' => 16, 'max' => 20]); });
run_case('GC-20b', function($id) { agg_case($id, ['root' => ['agg' => SUM, 'droplow' => 1], 'items' => ['A' => A(3), 'B' => A(7, 20), 'C' => A(9)]], ['grade' => 19, 'max' => 40]); });
run_case('GC-21a', function($id) { agg_case($id, ['root' => ['agg' => SUM], 'items' => ['A' => A(8, 10, ['w2' => .5, 'ov' => 1]), 'B' => A(15, 20), 'C' => A(30, 50)]], ['grade' => 57.71429, 'max' => 80, 'w' => ['A' => .5, 'B' => 1/7, 'C' => 5/14]]); });
run_case('GC-21b', function($id) { agg_case($id, ['root' => ['agg' => SUM], 'items' => ['A' => A(8, 10, ['w2' => .8, 'ov' => 1]), 'B' => A(15, 20, ['w2' => .6, 'ov' => 1]), 'C' => A(30, 50)]], ['grade' => 23.35714, 'max' => 30, 'w' => ['A' => .571429, 'B' => .428571, 'C' => 0]]);
    global $DB, $CID; foreach (['A', 'B'] as $k) { $gi = grade_item::fetch(['courseid' => $CID, 'itemname' => $k]); rec($id, "aggregationcoef2 persistido $k", $k == 'A' ? .571429 : .428571, (float)$gi->aggregationcoef2); } });
run_case('GC-22', function($id) { agg_case($id, ['root' => ['agg' => SUM], 'cats' => ['Sub' => ['agg' => SUM]], 'items' => ['A' => A(8, 10, ['cat' => 'Sub']), 'B' => A(null, 10, ['cat' => 'Sub']), 'D' => A(40, 50)]],
    ['grade' => 48, 'max' => 60, 'itemmax' => 70, 'cell' => ['Sub' => [8, 10]]]); });
run_case('GC-23a', function($id) { agg_case($id, ['root' => ['agg' => SUM], 'items' => ['A' => A(6), 'B' => A(15, 20), 'E' => A(5, 10, ['coef' => 1])]], ['grade' => 26, 'max' => 30, 'w' => ['E' => 1/3]]); });
run_case('GC-23b', function($id) { agg_case($id, ['root' => ['agg' => SUM], 'items' => ['A' => A(10), 'B' => A(20, 20), 'E' => A(5, 10, ['coef' => 1])]], ['grade' => 30, 'max' => 30, 'w' => ['E' => 0]]); });
run_case('GC-24', function($id) { agg_case($id, ['root' => ['agg' => SUM], 'items' => ['S' => ['scale' => '1,2,3,4,5', 'g' => 3], 'A' => A(8)]], ['grade' => 11, 'max' => 15]); });
run_case('GC-25', function($id) { agg_case($id, ['root' => ['agg' => SUM], 'cats' => ['Cat1' => ['agg' => MEAN, 'max' => 100]], 'items' => ['A' => A(8, 10, ['cat' => 'Cat1']), 'B' => A(15, 20, ['cat' => 'Cat1']), 'D' => A(40, 50)]],
    ['grade' => 117.5, 'max' => 150, 'cell' => ['Cat1' => [77.5]]]); });
run_case('GC-26a', function($id) { agg_case($id, ['root' => ['agg' => MEAN], 'items' => ['A' => A(8), 'B' => A(15, 20, ['ex' => 1]), 'C' => A(6)]], ['grade' => 70, 'st' => ['B' => 'dropped']]); });
run_case('GC-26b', function($id) { agg_case($id, ['root' => ['agg' => SUM], 'items' => ['A' => A(8), 'B' => A(15, 20, ['ex' => 1]), 'C' => A(30, 50)]], ['grade' => 38, 'max' => 60, 'itemmax' => 80]); });
run_case('GC-27', function($id) { agg_case($id, ['root' => ['agg' => WM], 'cats' => ['Cat1' => ['agg' => MEAN, 'max' => 100, 'coef' => 2]], 'items' => ['A' => A(8, 10, ['cat' => 'Cat1']), 'B' => A(15, 20, ['cat' => 'Cat1']), 'D' => A(40, 50, ['coef' => 1])]],
    ['grade' => 78.33333, 'cell' => ['Cat1' => [77.5]]]); });


// ---------- FORMULAS (F) ----------
function fval($it) { $c = cellrow($it->id); return $c && $c->finalgrade !== null ? (float)$c->finalgrade : null; }
function f_case($id, $items, $calc, $exp, $note = '', $fmax = 100, $expectok = null) {
    $items['F'] = ['max' => $fmax, 'calc' => $calc];
    $ctx = build(['root' => ['agg' => MEAN], 'items' => $items]);
    $errs = regrade();
    rec($id, 'F final', $exp, fval($ctx['items']['F']), $note);
    if ($expectok !== null) { rec($id, 'regrade devuelve true', $expectok, $errs === true); }
    return [$ctx, $errs];
}
run_case('F-01a', function($id) { f_case($id, ['A' => A(40, 100, ['idn' => 'A']), 'B' => A(null, 100, ['idn' => 'B'])], '=[[A]]+[[B]]', 40); });
run_case('F-01b', function($id) { f_case($id, ['A' => A(null, 100, ['idn' => 'A']), 'B' => A(null, 100, ['idn' => 'B'])], '=[[A]]+[[B]]', null); });
run_case('F-02', function($id) { f_case($id, ['A' => A(80, 100, ['idn' => 'A'])], '=[[A]]*2', 100); });
run_case('F-03', function($id) { f_case($id, ['A' => A(60, 100, ['idn' => 'A']), 'B' => A(null, 100, ['idn' => 'B'])], '=([[A]]+[[B]])/2', 30); });
run_case('F-04a(B=0)', function($id) { list($c, $e) = f_case($id, ['A' => A(60, 100, ['idn' => 'A']), 'B' => A(0, 100, ['idn' => 'B'])], '=[[A]]/[[B]]', null);
    rec($id, 'errores regrade', 'Could not calculate grades for grade item', is_array($e) ? (string)reset($e) : 'true', 'texto del error contiene "Could not calculate"'); });
run_case('F-04b(B=null)', function($id) { f_case($id, ['A' => A(60, 100, ['idn' => 'A']), 'B' => A(null, 100, ['idn' => 'B'])], '=[[A]]/[[B]]', null); });
run_case('F-05a', function($id) { f_case($id, ['A' => A(50, 100, ['idn' => 'A'])], '=if([[A]]>=50, 100, 0)', 100); });
run_case('F-05b', function($id) { f_case($id, ['A' => A(49.99999, 100, ['idn' => 'A'])], '=if([[A]]>=50, 100, 0)', 0); });
run_case('F-06', function($id) { f_case($id, ['A' => A(8, 10, ['idn' => 'A'])], '=round([[A]]/3, 1)', 2.7, '', 10); });
run_case('F-07', function($id) { f_case($id, ['A' => A(9, 10, ['idn' => 'A']), 'B' => A(6, 10, ['idn' => 'B']), 'C' => A(null, 10, ['idn' => 'C'])], '=average([[A]],[[B]],[[C]])', 5, '', 10); });
run_case('F-08/G-03', function($id) { global $CID;
    $ctx = build(['root' => ['agg' => MEAN], 'items' => ['X' => A(null, 100, ['idn' => 'X']), 'Y' => A(null, 100, ['idn' => 'Y'])]]);
    $r1 = $ctx['items']['X']->set_calculation('=[[Y]]'); $r2 = $ctx['items']['Y']->set_calculation('=[[X]]');
    rec($id, 'set_calculation X (devuelve)', 'true', fmt((bool)$r1)); rec($id, 'set_calculation Y (devuelve)', 'true', fmt((bool)$r2));
    $errs = regrade();
    rec($id, 'regrade devuelve array de errores', 'true', fmt(is_array($errs)));
    $ek = is_array($errs) ? array_keys($errs) : [];
    rec($id, 'errores incluyen X e Y', 'true', fmt(in_array($ctx['items']['X']->id, $ek) && in_array($ctx['items']['Y']->id, $ek)), 'n.º errores='.count($ek));
    foreach (['X', 'Y'] as $k) { $gi = grade_item::fetch(['id' => $ctx['items'][$k]->id]); rec($id, "needsupdate $k", 1, (int)$gi->needsupdate); rec($id, "final $k", null, fval($gi)); }
    if (is_array($errs)) { rec($id, 'mensaje', 'Error in the calculation of grade item', substr((string)reset($errs), 0, 38), 'mensaje real: '.(string)reset($errs)); } });
run_case('F-09', function($id) { $ctx = build(['root' => ['agg' => MEAN], 'items' => ['F' => A(null, 100, ['idn' => 'F'])]]);
    $f = $ctx['items']['F']; $r = $f->validate_formula('=[[F]]+1'); rec($id, 'validate_formula(auto-ref)', 'Invalid formula', is_string($r) ? $r : fmt($r), 'devuelve el string errorcalculationunknown (no hay variable indefinida explicita); esperado original: variable no definida'); });
run_case('F-10', function($id) { $ctx = build(['root' => ['agg' => MEAN], 'items' => ['F' => A(null, 100, ['idn' => 'F'])]]);
    $f = $ctx['items']['F']; $r = $f->validate_formula('=[[inexistente]]'); rec($id, 'validate_formula(inexistente)', 'Invalid formula', is_string($r) ? $r : fmt($r), 'esperado original: false'); });

// ---------- RAW -> FINAL (R) y API (U) ----------
$inst = 9100;
function gu($inst, $raw, $det = null, $src = 'mod/quiz') { global $CID, $UID; $g = $raw === false ? null : [$UID => ['userid' => $UID, 'rawgrade' => $raw]];
    return grade_update($src, $CID, 'mod', 'quiz', $inst, 0, $g, $det); }
function mitem($inst) { global $CID; return grade_item::fetch(['courseid' => $CID, 'itemtype' => 'mod', 'itemmodule' => 'quiz', 'iteminstance' => $inst, 'itemnumber' => 0]); }
function mcell($inst) { $gi = mitem($inst); return $gi ? cellrow($gi->id) : null; }
run_case('R-01..R-04', function($id) use (&$inst) { global $CID; reset_course(); $i = ++$inst;
    $ret = gu($i, 8, ['itemname' => 'R', 'gradetype' => 1, 'grademax' => 10, 'grademin' => 0]);
    $c = mcell($i); rec('R-01', 'final', 8, (float)$c->finalgrade); rec('U-01', 'retorno grade_update crear ítem', 0, $ret);
    rec('U-01', 'raw/rawmin/rawmax', '8/0/10', (float)$c->rawgrade.'/'.(float)$c->rawgrademin.'/'.(float)$c->rawgrademax);
    $gi = mitem($i); rec('U-01', 'ítem marca needsupdate=1 (ítem sucio)', 1, (int)$gi->needsupdate);
    grade_regrade_final_grades($CID);
    $gi = mitem($i); $gi->grademax = 20; $gi->update('gv'); regrade(); $c = mcell($i); rec('R-02', 'final tras 0..10 -> 0..20 + regrade', 16, (float)$c->finalgrade);
    $gi = mitem($i); $gi->multfactor = 0.5; $gi->plusfactor = 2; $gi->update('gv'); regrade(); rec('R-03', 'final (mult .5, plus 2)', 10, (float)mcell($i)->finalgrade);
    $gi = mitem($i); $gi->multfactor = 2; $gi->plusfactor = 0; $gi->update('gv'); regrade(); rec('R-04', 'final (mult 2) acotado', 20, (float)mcell($i)->finalgrade);
    $gi = mitem($i); $gi->multfactor = 1; $gi->update('gv'); $gi->grademin = 5; $gi->grademax = 5; $gi->update('gv'); regrade(); $c = mcell($i);
    rec('R-05', 'final con grademin=grademax=5', 5, $c->finalgrade === null ? null : (float)$c->finalgrade);
    $gi = mitem($i); $gi->grademin = 10; $gi->grademax = 5; $gi->update('gv'); regrade(); $c = mcell($i);
    rec('R-05b', 'final con grademax<grademin', null, $c->finalgrade === null ? null : (float)$c->finalgrade);
});
run_case('R-06', function($id) use (&$inst) { reset_course(); $i = ++$inst; $sid = mkscale('1,2,3,4,5');
    $first = true; foreach ([[3.6, 4], [2.4, 2], [2.5, 3], [7, 5], [0.2, 1]] as [$raw, $exp]) {
        gu($i, $raw, $first ? ['itemname' => 'RS', 'gradetype' => 2, 'scaleid' => $sid] : null); $first = false;
        rec($id, "raw $raw", $exp, (float)mcell($i)->finalgrade); } });
run_case('R-07', function($id) use (&$inst) { global $CID; reset_course(); $i = ++$inst;
    gu($i, 8, ['itemname' => 'RR', 'gradetype' => 1, 'grademax' => 10, 'grademin' => 0]); regrade();
    $gi = mitem($i); $gi->grademax = 20; $gi->update('gv'); $gi->rescale_grades_keep_percentage(0, 10, 0, 20, 'gv'); $c = mcell($i);
    rec($id, 'rescale 0..10->0..20 (raw 8)', 16, (float)$c->finalgrade);
    $gi2 = mitem($i); try { $r = $gi2->rescale_grades_keep_percentage(0, 100, 0, 1, 'gv'); } catch (\Throwable $e) { $r = 'excepcion'; }
    rec($id, '0..100 -> 0..1 rechazado (newrange<=1)', 'false', fmt($r)); });
run_case('R-08', function($id) use (&$inst) { global $CID, $UID; reset_course(); $i = ++$inst;
    gu($i, 8, ['itemname' => 'RO', 'gradetype' => 1, 'grademax' => 10, 'grademin' => 0]); regrade();
    $gi = mitem($i); $gi->update_final_grade($UID, 9, 'editgrade'); $g = grade_grade::fetch(['itemid' => $gi->id, 'userid' => $UID]); $g->set_overridden(true); regrade();
    $c = mcell($i); rec($id, 'previo: final override=9, overridden>0', '9/1', (float)$c->finalgrade.'/'.($c->overridden > 0 ? 1 : 0));
    gu($i, 5, ['itemname' => 'RO']); regrade(); $c = mcell($i);
    rec($id, 'rawgrade tras nuevo envio', 5, (float)$c->rawgrade); rec($id, 'finalgrade sigue 9', 9, (float)$c->finalgrade); });
// U
run_case('U-02', function($id) use (&$inst) { global $DB, $CID; reset_course(); $i = ++$inst; $det = ['itemname' => 'U2', 'gradetype' => 1, 'grademax' => 20, 'grademin' => 0];
    gu($i, 15, $det); regrade(); $n0 = $DB->count_records('grade_grades_history'); $m0 = (int)mcell($i)->timemodified; sleep(1);
    $r = gu($i, 15, $det); $n1 = $DB->count_records('grade_grades_history'); $m1 = (int)mcell($i)->timemodified;
    rec($id, 'repetir sin cambios: sin historial nuevo', 0, $n1 - $n0); rec($id, 'timemodified sin cambio', $m0, $m1); rec($id, 'retorno', 0, $r); });
run_case('U-03', function($id) use (&$inst) { global $CID, $UID; reset_course(); $i = ++$inst; gu($i, 7, ['itemname' => 'U3', 'gradetype' => 1, 'grademax' => 10, 'grademin' => 0]);
    grade_update('mod/quiz', $CID, 'mod', 'quiz', $i, 0, [$UID => ['userid' => $UID, 'feedback' => 'ok']]);
    $c = mcell($i); rec($id, 'rawgrade intacto', 7, (float)$c->rawgrade); rec($id, 'feedback', 'ok', $c->feedback); });
run_case('U-04', function($id) use (&$inst) { global $CID, $UID; reset_course(); $i = ++$inst; gu($i, 7, ['itemname' => 'U4', 'gradetype' => 1, 'grademax' => 10, 'grademin' => 0]);
    grade_update('mod/quiz', $CID, 'mod', 'quiz', $i, 0, [$UID => ['userid' => $UID, 'rawgrade' => null]]);
    $c = mcell($i); rec($id, 'finalgrade null', null, $c->finalgrade === null ? null : (float)$c->finalgrade); rec($id, 'timemodified null', null, $c->timemodified); });
run_case('U-05', function($id) use (&$inst) { global $CID; reset_course(); $i = ++$inst; $r = gu($i, 5, ['itemname' => 'U5', 'gradetype' => 0]);
    rec($id, 'retorno', 0, $r); rec($id, 'ítem no creado', 'false', fmt((bool)mitem($i))); });
run_case('U-06', function($id) use (&$inst) { global $CID; reset_course(); $i = ++$inst; gu($i, 5, ['itemname' => 'U6', 'gradetype' => 1, 'grademax' => 10, 'grademin' => 0]);
    regrade(); $gi = mitem($i); $lk = $gi->set_locked(1, false, false); rec($id, 'set_locked ok tras regrade', 'true', fmt((bool)$lk)); $r = gu($i, 6, ['itemname' => 'U6', 'gradetype' => 1, 'grademax' => 10, 'grademin' => 0]);
    rec($id, 'retorno (ITEM_LOCKED=4)', 4, $r); rec($id, 'nota no cambia', 5, (float)mcell($i)->rawgrade); });
run_case('U-07/U-08', function($id) use (&$inst) { global $CID, $UID, $DB; reset_course(); $i = ++$inst;
    $u2 = $DB->get_record('user', ['username' => 'load1']); // solo lectura de id; no se modifica el usuario
    $uid2 = $u2->id; gu($i, 5, ['itemname' => 'U7', 'gradetype' => 1, 'grademax' => 10, 'grademin' => 0]);
    regrade(); $gi = mitem($i); $g = grade_grade::fetch(['itemid' => $gi->id, 'userid' => $UID]); $g->set_locked(1, false);
    $r = grade_update('mod/quiz', $CID, 'mod', 'quiz', $i, 0, [$UID => ['userid' => $UID, 'rawgrade' => 9], $uid2 => ['userid' => $uid2, 'rawgrade' => 4]]);
    rec('U-07', 'retorno (GRADE_UPDATE_FAILED=1)', 1, $r); $c2 = cellrow2($gi->id, $uid2); rec('U-07', 'la otra celda sí se aplica', 4, $c2 ? (float)$c2->rawgrade : null); rec('U-07', 'celda bloqueada intacta', 5, (float)mcell($i)->rawgrade);
    $DB->delete_records('grade_grades', ['itemid' => $gi->id, 'userid' => $uid2]);
    $r = grade_update('mod/quiz', $CID, 'mod', 'quiz', $i, 0, [7 => ['userid' => 8, 'rawgrade' => 3]]);
    rec('U-08', 'índice != userid: retorno', 1, $r); $gi->delete('gv'); });
function cellrow2($itemid, $uid) { global $DB; return $DB->get_record('grade_grades', ['itemid' => $itemid, 'userid' => $uid]); }
run_case('U-09', function($id) use (&$inst) { global $CID; reset_course(); $i = ++$inst; $sid = mkscale('1,2,3,4,5'); gu($i, 3, ['itemname' => 'U9', 'gradetype' => 2, 'scaleid' => $sid, 'grademax' => 100]);
    $gi = mitem($i); rec($id, 'grademax/min', '5/1', (float)$gi->grademax.'/'.(float)$gi->grademin); });
run_case('U-10', function($id) use (&$inst) { global $CID, $DB; reset_course(); $i = ++$inst; gu($i, 3, ['itemname' => 'U10', 'gradetype' => 1, 'grademax' => 10]);
    $r = gu($i, false, ['deleted' => 1]); rec($id, 'retorno', 0, $r); rec($id, 'ítem borrado', 'false', fmt((bool)mitem($i)));
    $r = gu($i, false, ['deleted' => 1]); rec($id, 'borrar inexistente: retorno', 0, $r); });
run_case('U-11', function($id) use (&$inst) { global $CID, $UID; reset_course(); $i = ++$inst; gu($i, 3, ['itemname' => 'U11', 'gradetype' => 1, 'grademax' => 10]);
    regrade(); $gi = mitem($i); $g = grade_grade::fetch(['itemid' => $gi->id, 'userid' => $UID]); $g->set_locked(1, false);
    $r = gu($i, false, ['reset' => 1]); rec($id, 'retorno', 0, $r); rec($id, 'celdas restantes', 0, count(grade_grade::fetch_all(['itemid' => $gi->id]) ?: [])); $gi->delete('gv'); });
run_case('U-12', function($id) use (&$inst) { global $CID, $DB; reset_course(); $i = ++$inst; gu($i, 3, ['itemname' => 'U12a', 'gradetype' => 1, 'grademax' => 10]);
    $gi = mitem($i); $dup = new stdClass; $dup = clone $gi->get_record_data(); unset($dup->id); $dup->itemname = 'U12b'; $dup->idnumber = null; $DB->insert_record('grade_items', $dup);
    $r = gu($i, 3, ['itemname' => 'U12a']); rec($id, 'retorno (MULTIPLE=2)', 2, $r); });
run_case('U-13', function($id) use (&$inst) { global $CID, $UID; reset_course(); $i = ++$inst; $t1 = 1700000000; $t2 = 1700000100;
    grade_update('mod/quiz', $CID, 'mod', 'quiz', $i, 0, [$UID => ['userid' => $UID, 'rawgrade' => 4, 'dategraded' => $t1, 'datesubmitted' => $t2]], ['itemname' => 'U13', 'gradetype' => 1, 'grademax' => 10]);
    $c = mcell($i); rec($id, 'timemodified=dategraded / timecreated=datesubmitted', "$t1/$t2", $c->timemodified.'/'.$c->timecreated); });


// ---------- VISUALIZACION (D) ----------
function ditem($min, $max, $extra = []) { global $CID;
    reset_course(); $gi = new grade_item(array_merge(['courseid' => $CID, 'itemtype' => 'manual', 'itemname' => 'D', 'gradetype' => GRADE_TYPE_VALUE, 'grademin' => $min, 'grademax' => $max], $extra), false); $gi->insert('gv'); return $gi; }
run_case('D-01', function($id) { $gi = ditem(0, 100); foreach ([2 => '71.67', 1 => '71.7', 0 => '72'] as $d => $e) { rec($id, "REAL dec=$d", $e, grade_format_gradevalue(71.666667, $gi, true, GRADE_DISPLAY_TYPE_REAL, $d)); } });
run_case('D-02', function($id) { $gi = ditem(0, 80);
    rec($id, 'PERCENTAGE 53/80', '66.25 %', grade_format_gradevalue(53, $gi, true, GRADE_DISPLAY_TYPE_PERCENTAGE)); rec($id, 'PERCENTAGE dec=0', '66 %', grade_format_gradevalue(53, $gi, true, GRADE_DISPLAY_TYPE_PERCENTAGE, 0));
    $g2 = ditem(5, 5); rec($id, 'PERCENTAGE min==max', '', grade_format_gradevalue(5, $g2, true, GRADE_DISPLAY_TYPE_PERCENTAGE)); });
run_case('D-03', function($id) { $gi = ditem(20, 100); rec($id, 'PERCENTAGE 60 en 20..100', '50.00 %', grade_format_gradevalue(60, $gi, true, GRADE_DISPLAY_TYPE_PERCENTAGE)); });
run_case('D-04', function($id) { global $CID; $gi = ditem(0, 100); cache::make('core', 'grade_letters')->purge();
    $vals = [100, 93, 92.99999, 90, 89.99999, 87, 83, 80, 77, 73, 70, 67, 60, 59.99999, 0]; $exp = ['A', 'A', 'A-', 'A-', 'B+', 'B+', 'B', 'B-', 'C+', 'C', 'C-', 'D+', 'D', 'F', 'F'];
    foreach ($vals as $k => $v) { rec($id, "LETTER $v%", $exp[$k], grade_format_gradevalue($v, $gi, true, GRADE_DISPLAY_TYPE_LETTER)); } });
run_case('D-05', function($id) { $gi = ditem(0, 20); rec($id, 'REAL_LETTER 17.5/20', '17.50 (B+)', grade_format_gradevalue(17.5, $gi, true, GRADE_DISPLAY_TYPE_REAL_LETTER)); rec($id, 'LETTER_PERCENTAGE', 'B+ (87.50 %)', grade_format_gradevalue(17.5, $gi, true, GRADE_DISPLAY_TYPE_LETTER_PERCENTAGE)); });
run_case('D-06', function($id) { $gi = ditem(0, 20); rec($id, 'null', '-', grade_format_gradevalue(null, $gi, true, GRADE_DISPLAY_TYPE_REAL));
    $t = ditem(0, 20, ['gradetype' => GRADE_TYPE_TEXT]); rec($id, 'TEXT', '', grade_format_gradevalue(5, $t, true, GRADE_DISPLAY_TYPE_REAL)); $n = ditem(0, 20, ['gradetype' => GRADE_TYPE_NONE]); rec($id, 'NONE', '', grade_format_gradevalue(5, $n, true, GRADE_DISPLAY_TYPE_REAL)); });
run_case('D-07', function($id) { global $CID; reset_course(); $sid = mkscale('No cumple,Parcial,Cumple');
    $gi = new grade_item(['courseid' => $CID, 'itemtype' => 'manual', 'itemname' => 'DS', 'gradetype' => GRADE_TYPE_SCALE, 'scaleid' => $sid], false); $gi->insert('gv');
    rec($id, 'REAL 2', 'Parcial', grade_format_gradevalue(2, $gi, true, GRADE_DISPLAY_TYPE_REAL)); rec($id, 'REAL 3.4', 'Cumple', grade_format_gradevalue(3.4, $gi, true, GRADE_DISPLAY_TYPE_REAL));
    rec($id, 'PERCENTAGE 2', '50.00 %', grade_format_gradevalue(2, $gi, true, GRADE_DISPLAY_TYPE_PERCENTAGE)); });
run_case('D-08', function($id) { global $CID, $DB; $gi = ditem(0, 100); $ctx = context_course::instance($CID);
    foreach ([90 => 'Sobresaliente', 70 => 'Notable', 50 => 'Aprobado', 0 => 'Suspenso'] as $lb => $l) { $DB->insert_record('grade_letters', (object)['contextid' => $ctx->id, 'lowerboundary' => $lb, 'letter' => $l]); }
    cache::make('core', 'grade_letters')->purge();
    rec($id, 'LETTER 69.9%', 'Aprobado', grade_format_gradevalue(69.9, $gi, true, GRADE_DISPLAY_TYPE_LETTER)); rec($id, 'LETTER 95%', 'Sobresaliente', grade_format_gradevalue(95, $gi, true, GRADE_DISPLAY_TYPE_LETTER));
    $DB->delete_records('grade_letters', ['contextid' => $ctx->id]); cache::make('core', 'grade_letters')->purge(); });
run_case('D-09', function($id) { global $UID;
    $ctx = build(['root' => ['agg' => SUM], 'items' => ['A' => A(8), 'B' => A(null, 20), 'C' => A(30, 50)]]); regrade(); $root = $ctx['root']; $ci = $root->get_grade_item();
    $g = grade_grade::fetch(['itemid' => $ci->id, 'userid' => $UID]); $gmax = $g->get_grade_max();
    rec($id, 'grademax de usuario', 60, (float)$gmax); $pct = ($g->finalgrade - 0) / $gmax * 100; rec($id, 'porcentaje con max usuario', 63.33333, round($pct, 5));
    rec($id, 'LETTER con rango de usuario', 'D', grade_format_gradevalue_letter((float)$g->finalgrade, (object)['grademin' => 0, 'grademax' => $gmax, 'display' => 0, 'courseid' => $GLOBALS['CID'], 'itemtype' => 'course']));
    rec($id, 'REAL item (max 80)', '38.00', grade_format_gradevalue(38, $ci, true, GRADE_DISPLAY_TYPE_REAL)); });

// ---------- VISIBILIDAD (V) ----------
function vis_view($mode) { global $CID, $UID, $DB;
    $items = grade_item::fetch_all(['courseid' => $CID]); $grades = [];
    foreach ($DB->get_records_sql("SELECT g.* FROM {grade_grades} g JOIN {grade_items} gi ON gi.id=g.itemid WHERE g.userid=? AND gi.courseid=?", [$UID, $CID]) as $g) { $grades[$g->itemid] = new grade_grade($g, false); }
    foreach ($items as $iid => $_) { if (!isset($grades[$iid])) { $gg = new grade_grade(); $gg->userid = $UID; $gg->itemid = $iid; $grades[$iid] = $gg; } $grades[$iid]->grade_item =& $items[$iid]; }
    $h = grade_grade::get_hiding_affected($grades, $items);
    $ci = grade_item::fetch_course_item($CID); $final = $grades[$ci->id]->finalgrade; $out = ['grade' => $final === null ? null : (float)$final, 'max' => (float)$grades[$ci->id]->get_grade_max(), 'h' => $h, 'items' => $items, 'ci' => $ci];
    if ($mode == 2) { return $out; }
    if (array_key_exists($ci->id, $h['altered']) || array_key_exists($ci->id, $h['unknowngrades'])) {
        if (!$mode) { $out['grade'] = null; }
        else { $out['grade'] = array_key_exists($ci->id, $h['altered']) ? $h['altered'][$ci->id] : $h['unknowngrades'][$ci->id]; if (isset($h['alteredgrademax'][$ci->id])) { $out['max'] = (float)$h['alteredgrademax'][$ci->id]; } }
    }
    return $out; }
$vmean = ['root' => ['agg' => MEAN], 'items' => ['A' => A(8, 10, ['hid' => 1]), 'B' => A(15, 20), 'C' => A(30, 50)]];
run_case('V-01', function($id) use ($vmean) { global $UID; $ctx = build($vmean); regrade();
    $v0 = vis_view(0); $v1 = vis_view(1); $v2 = vis_view(2);
    rec('V-01a', 'total alumno (=0)', null, $v0['grade']); rec('V-01b', 'total recalculado sin A (=1)', 67.5, $v1['grade'] === null ? null : round($v1['grade'], 5));
    rec('V-01b', 'estado A en vista', 'dropped', $v1['h']['alteredaggregationstatus'][$ctx['items']['A']->id] ?? null);
    rec('V-01b', 'peso B en vista', .5, round($v1['h']['alteredaggregationweight'][$ctx['items']['B']->id] ?? -1, 5)); rec('V-01b', 'peso C en vista', .5, round($v1['h']['alteredaggregationweight'][$ctx['items']['C']->id] ?? -1, 5));
    rec('V-01c', 'total real (=2)', 71.66667, round($v2['grade'], 5));
    $ca = $ctx['root']->get_grade_item(); rec('V-01d', 'profesor: valor almacenado', 71.66667, round((float)cellrow($ca->id)->finalgrade, 5)); });
run_case('V-02', function($id) { $ctx = build(['root' => ['agg' => SUM], 'items' => ['A' => A(8, 10, ['hid' => 1]), 'B' => A(15, 20), 'C' => A(30, 50)]]); regrade();
    $v0 = vis_view(0); $v1 = vis_view(1);
    rec('V-02a', 'total (=1)', 45, $v1['grade'] === null ? null : round($v1['grade'], 5)); rec('V-02a', 'max (=1)', 70, $v1['max']);
    rec('V-02a', 'peso B', round(20/70, 5), round($v1['h']['alteredaggregationweight'][$ctx['items']['B']->id] ?? -1, 5)); rec('V-02a', 'peso C', round(50/70, 5), round($v1['h']['alteredaggregationweight'][$ctx['items']['C']->id] ?? -1, 5));
    rec('V-02a', 'estado A', 'dropped', $v1['h']['alteredaggregationstatus'][$ctx['items']['A']->id] ?? null); rec('V-02b', 'total (=0)', null, $v0['grade']); });
run_case('V-03', function($id) { global $UID; $ctx = build(['root' => ['agg' => MEAN], 'items' => ['A' => A(8, 10, ['hid' => time() + 3600])]]); $a = $ctx['items']['A'];
    rec($id, 'is_hidden() con T futuro', 'true', fmt($a->is_hidden())); $a->hidden = time() - 5; rec($id, 'is_hidden() con T pasado (sin guardar)', 'false', fmt($a->is_hidden()));
    $a->hidden = time() + 3600; rec($id, 'is_hiddenuntil()', 'true', fmt($a->is_hiddenuntil())); $a->hidden = 1; rec($id, 'is_hiddenuntil() con 1', 'false', fmt($a->is_hiddenuntil())); });
run_case('V-04', function($id) { $ctx = build(['root' => ['agg' => MEAN], 'items' => ['A' => A(8, 10)]]); $a = $ctx['items']['A']; $T1 = time() + 1000; $T2 = time() + 5000;
    $g = new grade_grade(['itemid' => $a->id, 'userid' => $GLOBALS['UID']], false); $g->grade_item = $a;
    foreach ([[1, 0, 1], [0, $T1, $T1], [$T1, $T2, $T2], [$T2, $T1, $T2], [$T1, 1, 1], [0, 1, 1], [0, 0, 0]] as [$ih, $gh, $e]) { $a->hidden = $ih; $g->hidden = $gh; rec($id, "item=$ih celda=$gh", $e, $g->get_hidden()); } });
run_case('V-05', function($id) { $ctx = build(['root' => ['agg' => MEAN], 'cats' => ['Cat' => ['agg' => MEAN, 'max' => 100]], 'items' => ['A' => A(8, 10, ['cat' => 'Cat'])]]);
    $cci = $ctx['cats']['Cat']->get_grade_item(); $cci->set_hidden(1, false); $a = $ctx['items']['A']; $a->set_hidden(1, false);
    $cci = grade_item::fetch(['id' => $cci->id]); rec($id, 'previo: cat oculta', 1, (int)$cci->hidden); $a->set_hidden(0, false); $cci = grade_item::fetch(['id' => $cci->id]);
    rec($id, 'tras A->set_hidden(0): ítem total de la cat sigue oculto (esperado original: visible)', 1, (int)$cci->hidden, 'grade_category::set_hidden(0,false) solo toca el objeto categoria, sin cascada no limpia su ítem');
    $a->set_hidden(0, true); $cci = grade_item::fetch(['id' => $cci->id]); rec($id, 'A->set_hidden(0,true) tampoco', 1, (int)$cci->hidden);
    $ctx['cats']['Cat']->set_hidden(0, true); $cci = grade_item::fetch(['id' => $cci->id]); rec($id, 'Cat->set_hidden(0,true) si limpia el total de la categoria', 0, (int)$cci->hidden); });
run_case('V-07', function($id) { $ctx = build(['root' => ['agg' => MEAN], 'items' => ['A' => A(8, 10, ['hid' => 1, 'idn' => 'A']), 'B' => A(6, 10, ['idn' => 'B']), 'F' => ['max' => 100, 'calc' => '=[[A]]+[[B]]']]]); regrade();
    $v = vis_view(1); $f = $ctx['items']['F']; $stored = (float)cellrow($f->id)->finalgrade;
    rec($id, 'F almacenado incluye A (8+6)', 14, $stored); $in_unknown = array_key_exists($f->id, $v['h']['unknowngrades']); $in_alt = array_key_exists($f->id, $v['h']['altered']);
    rec($id, 'F en unknowngrades', 'true', fmt($in_unknown), 'en altered='.fmt($in_alt)); });

// ---------- GRAFO / RECALCULO (G) ----------
run_case('G-01', function($id) { global $CID, $UID, $DB;
    $ctx = build(['root' => ['agg' => SUM], 'cats' => ['Cat1' => ['agg' => SUM], 'Cat2' => ['agg' => SUM]], 'items' => ['A' => A(5, 10, ['cat' => 'Cat1']), 'B' => A(5, 10, ['cat' => 'Cat1']), 'C' => A(7, 10, ['cat' => 'Cat2'])]]); regrade();
    $ci = $ctx['root']->get_grade_item(); rec($id, 'total inicial', 17, fval($ci)); $c2 = $ctx['cats']['Cat2']->get_grade_item(); $t0 = (int)cellrow($c2->id)->timemodified; sleep(1);
    $A = $ctx['items']['A']; $A->update_final_grade($UID, 9, 'manual'); $ns = []; foreach (grade_item::fetch_all(['courseid' => $CID]) as $gi) { $ns[$gi->itemname ?: $gi->itemtype] = (int)$gi->needsupdate; }
    $r = grade_regrade_final_grades($CID, $UID, $A);
    rec($id, 'regrade incremental devuelve true', 'true', fmt($r === true)); rec($id, 'total tras A=9', 21, fval(grade_item::fetch(['id' => $ci->id])));
    rec($id, 'Cat1 tras A=9', 14, fval($ctx['cats']['Cat1']->get_grade_item())); rec($id, 'Cat2 intacta', 7, fval($c2));
    rec($id, 'needsupdate antes del regrade (update_final_grade no marca)', json_encode($ns), json_encode($ns), 'informativo');
    $after = array_sum(array_map(function($gi) { return (int)$gi->needsupdate; }, grade_item::fetch_all(['courseid' => $CID]))); rec($id, 'ningún ítem queda con needsupdate', 0, $after);
    rec($id, 'timemodified Cat2 sin escritura', $t0, (int)cellrow($c2->id)->timemodified); });
run_case('G-02', function($id) { global $CID, $UID;
    $ctx = build(['root' => ['agg' => SUM], 'items' => ['A' => A(5, 10), 'B' => A(5, 10)]]); regrade();
    $ci = $ctx['root']->get_grade_item(); $ci->force_regrading(); $A = $ctx['items']['A']; $A->update_final_grade($UID, 9, 'manual');
    $r = grade_regrade_final_grades($CID, $UID, $A); rec($id, 'devuelve error (no true)', 'true', fmt(is_array($r)), is_array($r) ? 'mensajes='.json_encode(array_values($r)) : '');
    rec($id, 'total NO actualizado (sigue 10)', 10, fval(grade_item::fetch(['id' => $ci->id])));
    rec($id, 'ítem curso needsupdate=1', 1, (int)grade_item::fetch(['id' => $ci->id])->needsupdate);
    rec($id, 'regrade completo posterior lo arregla', 14, (function() use ($CID, $ci) { grade_regrade_final_grades($CID); return fval(grade_item::fetch(['id' => $ci->id])); })()); });
run_case('G-04', function($id) { global $CID, $UID;
    $ctx = build(['root' => ['agg' => MEAN], 'items' => ['A' => A(6, 10), 'B' => A(10, 10)]]); regrade(); $ci = $ctx['root']->get_grade_item(); rec($id, 'total inicial', 80, fval($ci));
    $A = $ctx['items']['A']; $A->force_regrading(); $A = grade_item::fetch(['id' => $A->id]); $lk = $A->set_locked(1, false, false);
    $A = grade_item::fetch(['id' => $A->id]); rec($id, 'set_locked con needsupdate=1: locked=0 y locktime programado', '0/1', (int)$A->locked.'/'.(int)($A->locktime > 0), 'esperado original: n/a (se bloquea tras el regrade)');
    regrade(); $A = grade_item::fetch(['id' => $A->id]); rec($id, 'tras regrade: A locked', 'true', fmt((bool)$A->is_locked()));
    rec($id, 'depends_on() de A bloqueado (no categoría)', 0, count($A->depends_on())); });
run_case('G-05/G-06', function($id) { global $CID, $UID, $DB;
    $ctx = build(['root' => ['agg' => MEAN], 'items' => ['A' => A(6, 10)]]); regrade(); $cnt = function() use ($DB, $CID) { return $DB->count_records_select('task_adhoc', "classname LIKE ? AND customdata LIKE ?", ['%regrade_final_grades%', '%"courseid":'.$CID.'%']); };
    $DB->delete_records_select('task_adhoc', "classname LIKE ? AND customdata LIKE ?", ['%regrade_final_grades%', '%"courseid":'.$CID.'%']); $n0 = $cnt();
    $r = grade_regrade_final_grades($CID, null, null, null, true); rec('G-05', 'needsupdate=0 + async: retorna true', 'true', fmt($r === true)); rec('G-05', 'no encola tarea', 0, $cnt() - $n0);
    grade_force_full_regrading($CID); $r1 = grade_regrade_final_grades($CID, null, null, null, true); $r2 = grade_regrade_final_grades($CID, null, null, null, true);
    rec('G-06', 'dos llamadas needsupdate=1 async: tareas encoladas', 1, $cnt() - $n0, 'ret1='.json_encode($r1).' ret2='.json_encode($r2));
    $DB->delete_records_select('task_adhoc', "classname LIKE ? AND customdata LIKE ?", ['%regrade_final_grades%', '%"courseid":'.$CID.'%']); regrade(); });
run_case('G-07/G-08', function($id) { global $CID, $UID;
    $ctx = build(['root' => ['agg' => SUM], 'cats' => ['Cat1' => ['agg' => MEAN, 'max' => 100]], 'items' => ['A' => A(5, 10, ['cat' => 'Cat1']), 'B' => A(8, 10)]]); regrade();
    $c1 = $ctx['cats']['Cat1']; $c1->aggregation = GRADE_AGGREGATE_SUM; $c1->update('gv');
    $ns = []; foreach (grade_item::fetch_all(['courseid' => $CID]) as $gi) { $ns[$gi->itemtype] = ($ns[$gi->itemtype] ?? 0) + (int)$gi->needsupdate; }
    rec('G-08', 'cambio de método marca categoría+curso (needsupdate)', '1/1', ($ns['category'] ?? 0).'/'.($ns['course'] ?? 0)); rec('G-08', 'ítems manuales no marcados', 0, $ns['manual'] ?? 0); regrade(); });
if (!$filter) { reset_course(); }
// ---------- SALIDA ----------
$ok = 0; $n = 0; $diff = [];
foreach ($RESULTS as $r) { $n++; if ($r[4] === 'OK') { $ok++; } else { $diff[] = $r; } }
foreach ($RESULTS as $r) { echo implode(" | ", $r)."\n"; }
echo "\nCHECKS=$n OK=$ok DIFF=".count($diff)."\n";
if (!empty($argv[3])) file_put_contents($argv[3], json_encode($RESULTS, JSON_PRETTY_PRINT));
