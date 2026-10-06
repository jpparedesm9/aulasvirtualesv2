<?php
// Validacion empirica del motor de preguntas de Moodle 5.0.x (question_engine + qtypes + qbehaviours + versionado + microbenchmark).
// Uso: php -d max_input_vars=6000 validacion-motor-preguntas.php [MOODLE_DIR] [filtro-regex-sobre-id-o-grupo] [salida.json]
//   Grupos: G (calificacion por qtype, en memoria), B (comportamientos), T (total/varios), V (versionado y quiz en BD), P (microbenchmark, informativo)
// Estilo de salida: id | grupo/qtype | caso | esperado | observado | OK/DIFF | nota
// - G/B/T usan question_definition en memoria construidas con los helpers de pruebas del propio Moodle (question/type/*/tests/helper.php)
//   o a mano, pasan por question_engine real (make_questions_usage_by_activity, start_question, process_all_actions, finish_all_questions).
// - V crea (si hace falta) el curso LIVE_qe_motor, un mod_qbank con categoria hija, preguntas persistidas (save_question), un quiz y un usuario qe_student1.
// - "esperado" sale de las tablas/formulas de moodle-profundo-tipos-pregunta-comportamientos.md (lectura de codigo); "observado" es lo que devuelve la instancia.
define('CLI_SCRIPT', true);
$moodledir = ($argv[1] ?? '') ?: '/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle';
$filter = $argv[2] ?? '';
require($moodledir.'/config.php');
require_once($CFG->libdir.'/gradelib.php');
require_once($CFG->dirroot.'/course/lib.php');
require_once($CFG->dirroot.'/user/lib.php');
require_once($CFG->dirroot.'/question/engine/lib.php');
require_once($CFG->dirroot.'/question/type/questionbase.php');
require_once($CFG->dirroot.'/question/type/calculated/question.php');
require_once($CFG->dirroot.'/question/type/numerical/question.php');
\core\session\manager::set_user(get_admin());
error_reporting(E_ALL & ~E_DEPRECATED & ~E_NOTICE & ~E_WARNING);
const TOL = 1e-6;
foreach (['numerical', 'calculated', 'multichoice', 'ordering', 'shortanswer', 'match', 'gapselect', 'ddwtos', 'ddmarker', 'ddimageortext', 'multianswer'] as $t) { question_bank::get_qtype($t); }
require_once($CFG->dirroot.'/question/type/calculated/questiontype.php');

$RESULTS = []; $BENCH = [];

// ---------------------------------------------------------------- infraestructura
/** Carga question_test_helper y test_question_maker sin arrastrar PHPUnit (extrae las dos clases de question/engine/tests/helpers.php). */
/** Incluye un helper de pruebas de qtype quitando los require_once de tests/helper(s).php (arrastran PHPUnit). */
function qe_include_helper($file) {
    static $done = [];
    if (isset($done[$file])) { return; }
    $done[$file] = true;
    $h = preg_replace('~^\s*require_once\([^;]*tests/helpers?\.php\'\);\s*$~m', '', file_get_contents($file));
    $f = sys_get_temp_dir().'/qe_helper_'.getmypid().'_'.md5($file).'.php'; file_put_contents($f, $h); require($f); unlink($f);
}
function load_question_makers() {
    global $CFG;
    $src = file_get_contents($CFG->dirroot.'/question/engine/tests/helpers.php');
    $a = strpos($src, 'abstract class question_test_helper'); $b = strpos($src, 'abstract class testing_db_record_builder');
    $code = str_replace('include_once($file);', 'qe_include_helper($file);', substr($src, $a, $b - $a));
    $f = sys_get_temp_dir().'/qe_makers_'.getmypid().'.php';
    file_put_contents($f, "<?php\ndefined('MOODLE_INTERNAL') || die();\n".$code); require_once($f); unlink($f);
    qe_include_helper($CFG->dirroot.'/question/type/calculated/tests/helper.php');   // define tambien qtype_calculated_test_dataset_loader
}
load_question_makers();

function fmt($v) {
    if (is_bool($v)) { return $v ? 'true' : 'false'; }
    if (is_null($v)) { return 'null'; }
    if (is_float($v)) { return rtrim(rtrim(number_format($v, 6, '.', ''), '0'), '.') ?: '0'; }
    if (is_array($v)) { return json_encode($v, JSON_UNESCAPED_UNICODE); }
    return (string)$v;
}
function rec($id, $group, $case, $exp, $obs, $note = '', $ok = null) {
    global $RESULTS, $filter;
    if ($ok === null) { $ok = fmt($exp) === fmt($obs); }
    $RESULTS[] = [$id, $group, $case, fmt($exp), fmt($obs), $ok ? 'OK' : 'DIFF', $note];
}
/** Compara (estado, fraccion[, nota]) con tolerancia. $exp/$obs = ['state'=>, 'fraction'=>, 'mark'=>?]. */
function rec_sf($id, $group, $case, $exp, $obs, $note = '') {
    $ok = ($exp['state'] === $obs['state']);
    if ($ok && array_key_exists('fraction', $exp)) {
        $ok = (is_null($exp['fraction']) && is_null($obs['fraction'])) || (!is_null($exp['fraction']) && !is_null($obs['fraction']) && abs($exp['fraction'] - $obs['fraction']) < TOL);
    }
    if ($ok && isset($exp['mark'])) { $ok = !is_null($obs['mark']) && abs($exp['mark'] - $obs['mark']) < 1e-5; }
    $s = function($x) { return $x['state'].' f='.fmt($x['fraction'] ?? null).(isset($x['mark']) ? ' mark='.fmt($x['mark']) : ''); };
    rec($id, $group, $case, $s($exp), $s($obs), $note, $ok);
}
function run_case($id, $group, $f) {
    global $filter, $RESULTS;
    if ($filter && !preg_match('/'.$filter.'/i', $id.' '.$group)) { return; }
    try { $f($id); } catch (\Throwable $e) {
        $RESULTS[] = [$id, $group, 'EXCEPCION', '-', get_class($e).': '.substr($e->getMessage(), 0, 160), 'DIFF', basename($e->getFile()).':'.$e->getLine()];
    }
}

/** Crea un uso de preguntas, anade la pregunta ya definida y la inicia. Devuelve [quba, slot]. */
function qstart($q, $beh = 'deferredfeedback', $maxmark = 1.0, $variant = 1) {
    $quba = question_engine::make_questions_usage_by_activity('core_question', context_system::instance());
    $quba->set_preferred_behaviour($beh);
    $slot = $quba->add_question($q, $maxmark);
    $quba->start_question($slot, $variant);
    return [$quba, $slot];
}
/** Simula el POST del navegador para una pregunta (como question_testcase::response_data_to_post). */
function qpost($quba, $slot, array $data) {
    $prefix = $quba->get_field_prefix($slot);
    $full = ['slots' => $slot, $prefix.':sequencecheck' => $quba->get_question_attempt($slot)->get_sequence_check_count()];
    foreach ($data as $k => $v) { $full[$prefix.$k] = $v; }
    $quba->process_all_actions(time(), $full);
}
function qobs($quba, $slot) {
    $qa = $quba->get_question_attempt($slot);
    $fr = $qa->get_fraction();
    return ['state' => (string)$qa->get_state(), 'fraction' => is_null($fr) ? null : (float)$fr, 'mark' => $qa->get_mark(), 'steps' => $qa->get_num_steps()];
}
/**
 * Ejecuta una secuencia de pasos. Pasos: ['save'|'submit', data|callable($q)], ['finish'], ['tryagain'], ['seen'], ['manual', mark, comment],
 * ['raw', data] (data tal cual, con claves '-xxx' si son vars de comportamiento).
 * Devuelve ['trace'=>[estado...], 'obs'=>final, 'quba'=>, 'slot'=>, 'err'=>]
 */
function qrun($q, $beh, array $steps, $maxmark = 1.0, $variant = 1) {
    list($quba, $slot) = qstart($q, $beh, $maxmark, $variant);
    $trace = [(string)$quba->get_question_attempt($slot)->get_state()]; $err = '';
    foreach ($steps as $st) {
        $kind = $st[0];
        try {
            $data = $st[1] ?? [];
            if (is_callable($data)) { $data = $data($quba->get_question($slot)); }
            switch ($kind) {
                case 'save': qpost($quba, $slot, $data ?: []); break;
                case 'submit': qpost($quba, $slot, ($data ?: []) + ['-submit' => 1]); break;
                case 'tryagain': qpost($quba, $slot, ['-tryagain' => 1]); break;
                case 'seen': qpost($quba, $slot, ['-seen' => 1]); break;
                case 'raw': qpost($quba, $slot, $data); break;
                case 'finish': $quba->finish_all_questions(); break;
                case 'manual': $quba->manual_grade($slot, $st[2] ?? 'comentario', $st[1], FORMAT_HTML); break;
            }
        } catch (\Throwable $e) { $err = get_class($e).': '.substr($e->getMessage(), 0, 120); }
        $trace[] = (string)$quba->get_question_attempt($slot)->get_state();
    }
    return ['trace' => $trace, 'obs' => qobs($quba, $slot), 'quba' => $quba, 'slot' => $slot, 'err' => $err];
}
/** Caso de calificacion: una respuesta (o ninguna) + finish con deferredfeedback. */
function G($id, $qtype, $desc, $qf, $resp, $expstate, $expfrac, $o = []) {
    run_case($id, 'G/'.$qtype, function($id) use ($qtype, $desc, $qf, $resp, $expstate, $expfrac, $o) {
        $q = $qf();
        $steps = [];
        if ($resp !== null) { $steps[] = ['save', $resp]; }
        $steps[] = ['finish'];
        $r = qrun($q, $o['beh'] ?? 'deferredfeedback', $steps, $o['maxmark'] ?? 1.0, $o['variant'] ?? 1);
        $exp = ['state' => $expstate, 'fraction' => $expfrac];
        if (isset($o['maxmark'])) { $exp['mark'] = is_null($expfrac) ? null : $expfrac * $o['maxmark']; }
        if (isset($o['expmark'])) { $exp['mark'] = $o['expmark']; }
        rec_sf($id, 'G/'.$qtype, $desc, $exp, $r['obs'], ($o['note'] ?? '').($r['err'] ? ' ERR:'.$r['err'] : ''));
    });
}
// Atajos de construccion
function mk($qtype, $which = null) { return test_question_maker::make_question($qtype, $which); }
function alt($v, $n) { return ($v % $n) + 1; }       // otro valor distinto de $v dentro de 1..$n

// ---------------------------------------------------------------- fabricas de preguntas
function f_sa(array $answers, $usecase = false) {
    return function() use ($answers, $usecase) {
        $q = mk('shortanswer', 'frogtoad'); $q->usecase = $usecase; $q->answers = []; $i = 20;
        foreach ($answers as $a) { $q->answers[$i] = new question_answer($i, $a[0], $a[1], 'fb', FORMAT_HTML); $i++; }
        return $q;
    };
}
function f_mc_single(array $fracs, $penalty = 0.3333333) {
    return function() use ($fracs, $penalty) {
        $q = test_question_maker::make_a_multichoice_single_question(); $q->shuffleanswers = 0; $q->penalty = $penalty; $q->answers = []; $i = 30;
        foreach ($fracs as $k => $f) { $q->answers[$i] = new question_answer($i, chr(65 + $k), $f, 'fb', FORMAT_HTML); $i++; }
        return $q;
    };
}
function f_mc_multi(array $fracs) {
    return function() use ($fracs) {
        $q = test_question_maker::make_a_multichoice_multi_question(); $q->shuffleanswers = 0; $q->answers = []; $i = 30;
        foreach ($fracs as $k => $f) { $q->answers[$i] = new question_answer($i, chr(65 + $k), $f, 'fb', FORMAT_HTML); $i++; }
        return $q;
    };
}
/** Numerica: answers = [[texto, fraccion, tolerancia, tolerancetype?]] */
function f_num(array $answers, $unitdisplay = qtype_numerical::UNITNONE, $units = [], $gradingtype = 0, $unitpenalty = 0.0, $decsep = '.', $thousands = ',') {
    return function() use ($answers, $unitdisplay, $units, $gradingtype, $unitpenalty, $decsep, $thousands) {
        $q = mk('numerical', 'pi'); $q->answers = []; $i = 40;
        foreach ($answers as $a) { $an = new qtype_numerical_answer($i, $a[0], $a[1], 'fb', FORMAT_HTML, $a[2]); if (isset($a[3])) { $an->tolerancetype = $a[3]; } $q->answers[$i++] = $an; }
        $q->unitdisplay = $unitdisplay; $q->unitgradingtype = $gradingtype; $q->unitpenalty = $unitpenalty;
        $q->ap = new qtype_numerical_answer_processor($units, false, $decsep, $thousands);
        return $q;
    };
}

// ================================================================= GRUPO G: CALIFICACION POR QTYPE
// ---- truefalse (penalty=1 en el helper)
G('TF-01', 'truefalse', 'Respuesta correcta (verdadero)', fn() => mk('truefalse', 'true'), ['answer' => 1], 'gradedright', 1.0);
G('TF-02', 'truefalse', 'Respuesta incorrecta', fn() => mk('truefalse', 'true'), ['answer' => 0], 'gradedwrong', 0.0);
G('TF-03', 'truefalse', 'Sin respuesta + finish => gaveup, fraccion null', fn() => mk('truefalse', 'true'), null, 'gaveup', null);
G('TF-04', 'truefalse', 'Correcta con maxmark 2.5 => mark = fraction*maxmark', fn() => mk('truefalse', 'true'), ['answer' => 1], 'gradedright', 1.0, ['maxmark' => 2.5]);
G('TF-05', 'truefalse', 'Pregunta con correcta=falso, responde falso', fn() => mk('truefalse', 'false'), ['answer' => 0], 'gradedright', 1.0);
// ---- multichoice una respuesta (A=1, B=-1/3, C=-1/3)
G('MCS-01', 'multichoice', 'Single: opcion correcta', f_mc_single([1, -0.3333333, -0.3333333]), ['answer' => 0], 'gradedright', 1.0);
G('MCS-02', 'multichoice', 'Single: distractor con fraccion -1/3 => fraccion negativa conservada', f_mc_single([1, -0.3333333, -0.3333333]), ['answer' => 1], 'gradedwrong', -0.3333333, ['note' => 'la nota afirma que la fraccion puede ser negativa']);
G('MCS-03', 'multichoice', 'Single: sin respuesta => gaveup', f_mc_single([1, 0, 0]), null, 'gaveup', null);
G('MCS-04', 'multichoice', 'Single: opcion parcial 0.5', f_mc_single([1, 0.5, 0]), ['answer' => 1], 'gradedpartial', 0.5);
G('MCS-05', 'multichoice', 'Single: answer=-1 (sin seleccion) no es completa => gaveup', f_mc_single([1, 0, 0]), ['answer' => -1], 'gaveup', null);
// ---- multichoice multiple (A .5, B -1, C .5, D -1)
G('MCM-01', 'multichoice', 'Multi: A+C => 1', f_mc_multi([0.5, -1, 0.5, -1]), ['choice0' => 1, 'choice2' => 1], 'gradedright', 1.0);
G('MCM-02', 'multichoice', 'Multi: solo A => 0.5', f_mc_multi([0.5, -1, 0.5, -1]), ['choice0' => 1], 'gradedpartial', 0.5);
G('MCM-03', 'multichoice', 'Multi: A+B => suma -0.5 recortada a 0', f_mc_multi([0.5, -1, 0.5, -1]), ['choice0' => 1, 'choice1' => 1], 'gradedwrong', 0.0, ['note' => 'clamp(sum,0,1)']);
G('MCM-04', 'multichoice', 'Multi: B+D => -2 recortada a 0', f_mc_multi([0.5, -1, 0.5, -1]), ['choice1' => 1, 'choice3' => 1], 'gradedwrong', 0.0);
G('MCM-05', 'multichoice', 'Multi: 3 x 0.3333333 = 0.9999999 (> 0.999999) => gradedright', f_mc_multi([0.3333333, 0.3333333, 0.3333333, -1]), ['choice0' => 1, 'choice1' => 1, 'choice2' => 1], 'gradedright', 0.9999999, ['note' => 'borde del umbral de estado']);
G('MCM-06', 'multichoice', 'Multi: A+B+C (0.5-1+0.5=0) => 0', f_mc_multi([0.5, -1, 0.5, -1]), ['choice0' => 1, 'choice1' => 1, 'choice2' => 1], 'gradedwrong', 0.0);
G('MCM-07', 'multichoice', 'Multi: sin marcar => gaveup', f_mc_multi([0.5, -1, 0.5, -1]), null, 'gaveup', null);
G('MCM-08', 'multichoice', 'Multi: suma > 1 (A,B,C con .5/.5/.5) => recorte a 1', f_mc_multi([0.5, 0.5, 0.5, -1]), ['choice0' => 1, 'choice1' => 1, 'choice2' => 1], 'gradedright', 1.0);
// ---- shortanswer (frog 1, toad 0.8, * 0)
$frogtoad = [['frog', 1.0], ['toad', 0.8], ['*', 0.0]];
G('SA-01', 'shortanswer', 'Exacta "frog"', f_sa($frogtoad), ['answer' => 'frog'], 'gradedright', 1.0);
G('SA-02', 'shortanswer', 'Mayusculas ignoradas (usecase=0) "FROG"', f_sa($frogtoad), ['answer' => 'FROG'], 'gradedright', 1.0);
G('SA-03', 'shortanswer', 'Parcial "toad"', f_sa($frogtoad), ['answer' => 'toad'], 'gradedpartial', 0.8);
G('SA-04', 'shortanswer', 'Cae en "*" (fraccion 0) "newt"', f_sa($frogtoad), ['answer' => 'newt'], 'gradedwrong', 0.0);
G('SA-05', 'shortanswer', 'Espacios alrededor " frog " (se recorta)', f_sa($frogtoad), ['answer' => '  frog  '], 'gradedright', 1.0);
G('SA-06', 'shortanswer', 'usecase=1: "FROG" cae en "*"', f_sa($frogtoad, true), ['answer' => 'FROG'], 'gradedwrong', 0.0);
G('SA-07', 'shortanswer', 'usecase=1: "frog" exacta', f_sa($frogtoad, true), ['answer' => 'frog'], 'gradedright', 1.0);
G('SA-08', 'shortanswer', 'Comodin col*r con "colour"', f_sa([['col*r', 1.0], ['*', 0.0]]), ['answer' => 'colour'], 'gradedright', 1.0);
G('SA-09', 'shortanswer', 'Comodin col*r con "colr" (cero caracteres)', f_sa([['col*r', 1.0], ['*', 0.0]]), ['answer' => 'colr'], 'gradedright', 1.0);
G('SA-10', 'shortanswer', 'Comodin col*r con "cool" (no coincide)', f_sa([['col*r', 1.0], ['*', 0.0]]), ['answer' => 'cool'], 'gradedwrong', 0.0);
G('SA-11', 'shortanswer', 'Primera coincidencia gana: [fr* .5, frog 1] con "frog" => 0.5', f_sa([['fr*', 0.5], ['frog', 1.0]]), ['answer' => 'frog'], 'gradedpartial', 0.5, ['note' => 'orden de edicion importa']);
G('SA-12', 'shortanswer', 'Respuesta vacia => gaveup', f_sa($frogtoad), ['answer' => ''], 'gaveup', null);
G('SA-13', 'shortanswer', 'Respuesta "0" es completa y se califica', f_sa([['0', 1.0], ['*', 0.0]]), ['answer' => '0'], 'gradedright', 1.0);
G('SA-14', 'shortanswer', 'Comodin escapado a\\*b: "a*b" literal coincide', f_sa([['a\\*b', 1.0], ['*', 0.0]]), ['answer' => 'a*b'], 'gradedright', 1.0);
G('SA-15', 'shortanswer', 'Comodin escapado a\\*b: "axb" NO coincide', f_sa([['a\\*b', 1.0], ['*', 0.0]]), ['answer' => 'axb'], 'gradedwrong', 0.0);
G('SA-16', 'shortanswer', 'Normalizacion NFC: patron compuesto, respuesta descompuesta (e + U+0301)', f_sa([["caf\u{00e9}", 1.0], ['*', 0.0]]), ['answer' => "cafe\u{0301}"], 'gradedright', 1.0);
G('SA-17', 'shortanswer', 'Doble asterisco a**b equivale a comodin: "axyb"', f_sa([['a**b', 1.0], ['*', 0.0]]), ['answer' => 'axyb'], 'gradedright', 1.0);
G('SA-18', 'shortanswer', 'No existe "?" como comodin: patron fr?g con "frog"', f_sa([['fr?g', 1.0], ['*', 0.0]]), ['answer' => 'frog'], 'gradedwrong', 0.0);
G('SA-19', 'shortanswer', 'Sin "*" final y sin coincidencia => 0 gradedwrong', f_sa([['frog', 1.0]]), ['answer' => 'cat'], 'gradedwrong', 0.0);
G('SA-20', 'shortanswer', 'Maxmark 4 y parcial 0.8 => mark 3.2', f_sa($frogtoad), ['answer' => 'toad'], 'gradedpartial', 0.8, ['maxmark' => 4.0]);

// ---- numerical
$pi = [['3.14', 1.0, 0.01], ['3.1', 0.5, 0.1], ['*', 0.0, 0]];
G('N-01', 'numerical', 'Valor exacto 3.14', f_num($pi), ['answer' => '3.14'], 'gradedright', 1.0);
G('N-02', 'numerical', 'Borde superior nominal 3.14+0.01=3.15', f_num($pi), ['answer' => '3.15'], 'gradedright', 1.0, ['note' => 'incluye epsilon']);
G('N-03', 'numerical', 'Justo fuera 3.151 cae en 2a respuesta (3.1+-0.1, f=0.5)', f_num($pi), ['answer' => '3.151'], 'gradedpartial', 0.5);
G('N-04', 'numerical', 'Muy fuera: "*" => 0', f_num($pi), ['answer' => '4'], 'gradedwrong', 0.0);
G('N-05', 'numerical', 'Vacio => gaveup', f_num($pi), ['answer' => ''], 'gaveup', null);
G('N-06', 'numerical', 'Texto no numerico "abc"', f_num($pi), ['answer' => 'abc'], 'gradedwrong', 0.0, ['note' => 'observado: se califica (no es gaveup)']);
G('N-07', 'numerical', 'Espacios " 3.14 " se recortan', f_num($pi), ['answer' => ' 3.14 '], 'gradedright', 1.0);
$t1234 = [['1234.5', 1.0, 0], ['*', 0.0, 0]];
G('N-08', 'numerical', 'Separador de miles: "1,234.5" (en: decsep=. miles=,)', f_num($t1234, qtype_numerical::UNITNONE, [], 0, 0, '.', ','), ['answer' => '1,234.5'], 'gradedright', 1.0);
G('N-09', 'numerical', 'Coma decimal es-CO (decsep=, miles=.): "3,14"', f_num([['3.14', 1.0, 0], ['*', 0.0, 0]], qtype_numerical::UNITNONE, [], 0, 0, ',', '.'), ['answer' => '3,14'], 'gradedright', 1.0);
G('N-10', 'numerical', 'Locale en: "3,14" (miles=,) se lee como 314', f_num([['3.14', 1.0, 0], ['*', 0.0, 0]], qtype_numerical::UNITNONE, [], 0, 0, '.', ','), ['answer' => '3,14'], 'gradedwrong', 0.0, ['note' => 'trampa de locale: la coma es separador de miles en en']);
G('N-11', 'numerical', 'Notacion cientifica "1.5e2" vs 150', f_num([['150', 1.0, 0], ['*', 0.0, 0]]), ['answer' => '1.5e2'], 'gradedright', 1.0);
G('N-12', 'numerical', 'Notacion "1.5x10^2" vs 150', f_num([['150', 1.0, 0], ['*', 0.0, 0]]), ['answer' => '1.5x10^2'], 'gradedright', 1.0);
G('N-13', 'numerical', 'Notacion "1.5*10**2" vs 150', f_num([['150', 1.0, 0], ['*', 0.0, 0]]), ['answer' => '1.5*10**2'], 'gradedright', 1.0);
// tolerancias (tolerancetype 1 relative, 2 nominal, 3 geometric) con respuesta 100 y tol 0.1
$tolcases = [
  ['relative', 1, [['90', 'gradedright', 1.0], ['89.9', 'gradedwrong', 0.0], ['110', 'gradedright', 1.0], ['110.1', 'gradedwrong', 0.0]]],
  ['nominal',  2, [['100.1', 'gradedright', 1.0], ['100.2', 'gradedwrong', 0.0], ['99.9', 'gradedright', 1.0], ['99.8', 'gradedwrong', 0.0]]],
  ['geometric', 3, [['90.91', 'gradedright', 1.0], ['90.9', 'gradedwrong', 0.0], ['110', 'gradedright', 1.0], ['110.1', 'gradedwrong', 0.0]]],
];
foreach ($tolcases as $tc) { foreach ($tc[2] as $k => $c) {
    G('N-T'.$tc[1].'-'.($k + 1), 'numerical', "Tolerancia {$tc[0]} (100, tol 0.1): respuesta {$c[0]}", f_num([['100', 1.0, 0.1, $tc[1]], ['*', 0.0, 0]]), ['answer' => $c[0]], $c[1], $c[2], ['note' => $tc[0] == 'geometric' ? '[100/1.1, 100*1.1] = [90.909, 110]' : '']);
} }
G('N-T3-5', 'numerical', 'Geometrica con respuesta negativa -100: -109 dentro [-110,-90.909]', f_num([['-100', 1.0, 0.1, 3], ['*', 0.0, 0]]), ['answer' => '-109'], 'gradedright', 1.0);
// unidades (m=1, cm=100) selector; respuesta 1.25 m
$u = [['1.25', 1.0, 0], ['1.25', 0.5, 0.05], ['*', 0.0, 0]];
$uu = ['m' => 1, 'cm' => 100];
G('NU-01', 'numerical', 'Unidad select: 125 cm (convierte) => 1', f_num($u, qtype_numerical::UNITSELECT, $uu, 1, 0.5), ['answer' => '125', 'unit' => 'cm'], 'gradedright', 1.0);
G('NU-02', 'numerical', 'Unidad select: 1.25 m => 1', f_num($u, qtype_numerical::UNITSELECT, $uu, 1, 0.5), ['answer' => '1.25', 'unit' => 'm'], 'gradedright', 1.0);
G('NU-03', 'numerical', 'Unidad equivocada: 1.25 cm => penalizacion OUTOFMARK 0.5 => 0.5', f_num($u, qtype_numerical::UNITSELECT, $uu, 1, 0.5), ['answer' => '1.25', 'unit' => 'cm'], 'gradedpartial', 0.5, ['note' => 'el valor crudo 1.25 coincide; unidad mal => 1 - 0.5*1']);
G('NU-04', 'numerical', 'Parcial 1.28 m (2a respuesta .5), unidad bien => 0.5', f_num($u, qtype_numerical::UNITSELECT, $uu, 1, 0.5), ['answer' => '1.28', 'unit' => 'm'], 'gradedpartial', 0.5);
G('NU-05', 'numerical', 'Parcial 1.28 cm, unidad mal OUTOFMARK: .5 - .5*.5 = .25', f_num($u, qtype_numerical::UNITSELECT, $uu, 1, 0.5), ['answer' => '1.28', 'unit' => 'cm'], 'gradedpartial', 0.25);
G('NU-06', 'numerical', 'OUTOFMAX: 1.25 cm => 1 - 0.5 = 0.5', f_num($u, qtype_numerical::UNITSELECT, $uu, 2, 0.5), ['answer' => '1.25', 'unit' => 'cm'], 'gradedpartial', 0.5);
G('NU-07', 'numerical', 'OUTOFMAX: 1.28 cm => max(0.5-0.5,0)=0', f_num($u, qtype_numerical::UNITSELECT, $uu, 2, 0.5), ['answer' => '1.28', 'unit' => 'cm'], 'gradedwrong', 0.0);
G('NU-08', 'numerical', 'Unidad en el texto (UNITINPUT): "125 cm" => 1', f_num($u, qtype_numerical::UNITINPUT, $uu, 1, 0.5), ['answer' => '125 cm'], 'gradedright', 1.0);
G('NU-09', 'numerical', 'UNITINPUT: "1.25m" sin espacio => 1', f_num($u, qtype_numerical::UNITINPUT, $uu, 1, 0.5), ['answer' => '1.25m'], 'gradedright', 1.0);
G('NU-10', 'numerical', 'UNITINPUT: "1.25" sin unidad (graded) => penalizada 0.5', f_num($u, qtype_numerical::UNITINPUT, $uu, 1, 0.5), ['answer' => '1.25'], 'gradedpartial', 0.5);
G('NU-11', 'numerical', 'UNITINPUT con gradingtype=0 (unidad opcional): "1.25" => 1', f_num($u, qtype_numerical::UNITINPUT, $uu, 0, 0.5), ['answer' => '1.25'], 'gradedright', 1.0);
G('NU-12', 'numerical', 'UNITNONE + unitgradingtype=1 + penalty .5: 1.25 => penaliza igual?', f_num($u, qtype_numerical::UNITNONE, [], 1, 0.5), ['answer' => '1.25'], 'gradedpartial', 0.5, ['note' => 'trampa: con UNITNONE no hay unidad nunca "correcta"']);
// formato de respuesta correcta
run_case('NU-13', 'G/numerical', function($id) {
    $q = f_num($u = [['1.25', 1.0, 0], ['*', 0.0, 0]], qtype_numerical::UNITSELECT, ['m' => 1, 'cm' => 100], 1, 0.5)();
    list($quba, $slot) = qstart($q); $cr = $quba->get_question($slot)->get_correct_response();
    rec($id, 'G/numerical', 'get_correct_response con unidades select = {answer:1.25, unit:m}', ['answer' => '1.25', 'unit' => 'm'], $cr);
});

// ---- calculated / calculatedsimple / calculatedmulti
function f_calc_sum($which = 'sum', $qtype = 'calculated') { return function() use ($which, $qtype) { return mk($qtype, $which); }; }
function f_calc_tol($ttype, $tol) {
    return function() use ($ttype, $tol) {
        $q = mk('calculated', 'sum'); $q->answers = [];
        $a = new \qtype_calculated\qtype_calculated_answer(13, '100', 1.0, 'fb', FORMAT_HTML, $tol); $a->tolerancetype = $ttype; $a->correctanswerlength = 2; $a->correctanswerformat = 1;
        $b = new \qtype_calculated\qtype_calculated_answer(14, '*', 0.0, 'fb', FORMAT_HTML, 0); $b->correctanswerlength = 2; $b->correctanswerformat = 1;
        $q->answers = [13 => $a, 14 => $b];
        return $q;
    };
}
G('C-01', 'calculated', 'Variante 1 (a=1,b=5): "6" correcto', f_calc_sum(), ['answer' => '6'], 'gradedright', 1.0, ['variant' => 1]);
G('C-02', 'calculated', 'Variante 2 (a=3,b=4): "7" correcto', f_calc_sum(), ['answer' => '7'], 'gradedright', 1.0, ['variant' => 2]);
G('C-03', 'calculated', 'Variante 2 con la respuesta de la variante 1 ("6") => incorrecta', f_calc_sum(), ['answer' => '6'], 'gradedwrong', 0.0, ['variant' => 2]);
G('C-04', 'calculated', 'Variante 1 "-4" = {a}-{b} (fraccion 0)', f_calc_sum(), ['answer' => '-4'], 'gradedwrong', 0.0);
G('C-05', 'calculated', 'Variante 3 (3+0.01416=3.01416): valor completo "3.01416"', f_calc_sum(), ['answer' => '3.01416'], 'gradedright', 1.0, ['variant' => 3]);
G('C-05b', 'calculated', 'Variante 3: "3.01" (la respuesta mostrada, longitud 2 decimales) con tolerancia 0 => NO se acepta', f_calc_sum(), ['answer' => '3.01'], 'gradedwrong', 0.0, ['variant' => 3, 'note' => 'trampa: se compara con el valor sin redondear; get_correct_response muestra 3.01']);
run_case('C-05c', 'G/calculated', function($id) { list($quba, $slot) = qstart(mk('calculated', 'sum'), 'deferredfeedback', 1, 3); rec($id, 'G/calculated', 'get_correct_response() variante 3 (formato decimales, longitud 2)', '3.01', $quba->get_question($slot)->get_correct_response()['answer']); });
G('C-06', 'calculated', 'Variante 1: sin respuesta => gaveup', f_calc_sum(), null, 'gaveup', null);
foreach ([['relative', 1, [['90', 'gradedright', 1.0], ['89.9', 'gradedwrong', 0.0]]], ['nominal', 2, [['100.1', 'gradedright', 1.0], ['100.2', 'gradedwrong', 0.0]]], ['geometric', 3, [['90.91', 'gradedright', 1.0], ['90.9', 'gradedwrong', 0.0]]]] as $tc) {
    foreach ($tc[2] as $k => $c) { G('C-T'.$tc[1].'-'.($k + 1), 'calculated', "Tolerancia {$tc[0]} (100, 0.1) respuesta {$c[0]}", f_calc_tol($tc[1], 0.1), ['answer' => $c[0]], $c[1], $c[2]); }
}
run_case('C-07', 'G/calculated', function($id) {
    list($quba, $slot) = qstart(mk('calculated', 'sum'), 'deferredfeedback', 1, 2); $qa = $quba->get_question_attempt($slot);
    rec($id, 'G/calculated', 'start_attempt(variante 2) guarda _var_a=3,_var_b=4 en el primer paso', '3,4', $qa->get_step(0)->get_qt_var('_var_a').','.$qa->get_step(0)->get_qt_var('_var_b'));
    rec($id, 'G/calculated', 'question_attempt.variant = 2', 2, $qa->get_variant());
    rec($id, 'G/calculated', 'Numero de variantes del loader de prueba = 4', 4, $quba->get_question($slot)->get_num_variants());
    rec($id, 'G/calculated', 'Enunciado sustituido "What is 3 + 4?"', 'What is 3 + 4?', trim(strip_tags($qa->get_question_summary())));
});
run_case('C-08', 'G/calculated', function($id) {
    $cases = [['{a}+{b}', false], ['sin(0.5)*2', false], ['sqrt({a})+exp(1)', false], ['pow(2,3)', false], ['min(1,2,3)', false], ['pi()*2', false],
        ['2^3', true], ['{a}^2', true], ['system(1)', true], ['min(1)', true], ['1 // 2', true], ['sin(1,2)', true], ['abs()', true], ['3 # x', true], ['pow(2)', true], ['log(10,2)', false]];
    foreach ($cases as $c) { $err = qtype_calculated_find_formula_errors($c[0]); rec($id, 'G/calculated', 'Formula "'.$c[0].'" '.($c[1] ? 'rechazada' : 'aceptada'), $c[1] ? 'error' : 'ok', $err ? 'error' : 'ok', $err ? substr(strip_tags($err), 0, 80) : ''); }
});
run_case('C-09', 'G/calculated', function($id) {
    $q = mk('calculatedsimple', 'sum'); list($quba, $slot) = qstart($q, 'deferredfeedback', 1, 1);
    rec($id, 'G/calculatedsimple', 'qtype_calculatedsimple_question hereda de qtype_calculated_question (clase vacia)', 'true', fmt($q instanceof qtype_calculated_question));
    $rc = new ReflectionClass($q); rec($id, 'G/calculatedsimple', 'Metodos propios declarados en la clase calculatedsimple', 0, count(array_filter($rc->getMethods(), fn($m) => $m->class === $rc->getName())));
});
G('CS-01', 'calculatedsimple', 'Variante 1 "6" correcto', f_calc_sum('sum', 'calculatedsimple'), ['answer' => '6'], 'gradedright', 1.0);
G('CS-02', 'calculatedsimple', 'Variante 2 "7" correcto', f_calc_sum('sum', 'calculatedsimple'), ['answer' => '7'], 'gradedright', 1.0, ['variant' => 2]);
G('CS-03', 'calculatedsimple', 'Variante 1 "99" => 0', f_calc_sum('sum', 'calculatedsimple'), ['answer' => '99'], 'gradedwrong', 0.0);
// calculatedmulti: opcion 0 = {a}+{b} (1), 1 = {a}-{b} (0), 2 = {a}+2{b} (0)
G('CM-01', 'calculatedmulti', 'Single: opcion correcta (indice 0 sin barajar)', f_calc_sum('singleresponse', 'calculatedmulti'), ['answer' => 0], 'gradedright', 1.0);
G('CM-02', 'calculatedmulti', 'Single: opcion incorrecta (indice 1)', f_calc_sum('singleresponse', 'calculatedmulti'), ['answer' => 1], 'gradedwrong', 0.0);
G('CM-03', 'calculatedmulti', 'Single: sin respuesta => gaveup', f_calc_sum('singleresponse', 'calculatedmulti'), null, 'gaveup', null);
run_case('CM-04', 'G/calculatedmulti', function($id) {
    $q = mk('calculatedmulti', 'singleresponse'); list($quba, $slot) = qstart($q, 'deferredfeedback', 1, 2); $qa = $quba->get_question_attempt($slot);
    $txt = []; foreach ($quba->get_question($slot)->answers as $a) { $txt[] = trim(strip_tags($quba->get_question($slot)->make_html_inline($quba->get_question($slot)->format_text($a->answer, $a->answerformat, $qa, 'question', 'answer', $a->id)))); }
    rec($id, 'G/calculatedmulti', 'Opciones evaluadas en variante 2 (a=3,b=4): {={a}+{b}},{={a}-{b}},{={a}+2*{b}}', '7,-1,11', implode(',', $txt));
});
G('CM-05', 'calculatedmulti', 'Multi: marca solo la(s) correcta(s)', function() { $q = mk('calculatedmulti', 'multiresponse'); return $q; }, null, 'gaveup', null, ['note' => 'sin respuesta']);

// ---- match (4 stems, 3 opciones; stems y opciones barajados)
$matchresp = function($nwrong, $blank = []) { return function($q) use ($nwrong, $blank) { $r = $q->get_correct_response(); $i = 0; foreach ($r as $k => $v) { if (in_array($i, $blank, true)) { unset($r[$k]); } else if ($i < $nwrong) { $r[$k] = alt($v, count($q->choices)); } $i++; } return $r; }; };
G('M-01', 'match', '4/4 correctos', fn() => mk('match', 'foursubq'), fn($q) => $q->get_correct_response(), 'gradedright', 1.0);
G('M-02', 'match', '3/4 correctos => 0.75', fn() => mk('match', 'foursubq'), $matchresp(1), 'gradedpartial', 0.75);
G('M-03', 'match', '2/4 => 0.5', fn() => mk('match', 'foursubq'), $matchresp(2), 'gradedpartial', 0.5);
G('M-04', 'match', '0/4 (todos mal) => 0', fn() => mk('match', 'foursubq'), $matchresp(4), 'gradedwrong', 0.0);
G('M-05', 'match', 'Solo 1 stem contestado y correcto, resto en blanco => 0.25', fn() => mk('match', 'foursubq'), $matchresp(0, [1, 2, 3]), 'gradedpartial', 0.25, ['note' => 'gradable pero no completa']);
G('M-06', 'match', 'Sin respuesta => gaveup', fn() => mk('match', 'foursubq'), null, 'gaveup', null);
// ---- gapselect / ddwtos / ddimageortext
foreach (['gapselect' => 'fox', 'ddwtos' => 'fox', 'ddimageortext' => 'fox'] as $t => $w) {
    $n = $t == 'ddimageortext' ? 4 : 3;
    $resp = function($nwrong, $blank = 0) use ($t) { return function($q) use ($nwrong, $blank, $t) { $r = $q->get_correct_response(); $i = 0; foreach ($r as $k => $v) { if ($i >= $nwrong) { break; } $r[$k] = alt($v, 2); $i++; } if ($blank) { $j = 0; foreach ($r as $k => $v) { if ($j++ >= count($r) - $blank) { unset($r[$k]); } } } return $r; }; };
    $p = substr($t, 0, 3) == 'dd' ? 'DD' : 'GS';
    G($p.'-'.$t.'-1', $t, "$n/$n huecos correctos", fn() => mk($t, $w), fn($q) => $q->get_correct_response(), 'gradedright', 1.0);
    G($p.'-'.$t.'-2', $t, 'Un hueco mal => '.($n - 1).'/'.$n, fn() => mk($t, $w), $resp(1), 'gradedpartial', ($n - 1) / $n);
    G($p.'-'.$t.'-3', $t, 'Todos mal => 0', fn() => mk($t, $w), $resp($n), 'gradedwrong', 0.0);
    G($p.'-'.$t.'-4', $t, 'Solo el primero contestado bien (resto vacio) => 1/'.$n, fn() => mk($t, $w), function($q) { $r = $q->get_correct_response(); $f = array_key_first($r); return [$f => $r[$f]]; }, 'gradedpartial', 1 / $n);
    G($p.'-'.$t.'-5', $t, 'Sin respuesta => gaveup', fn() => mk($t, $w), null, 'gaveup', null);
}
// ---- ddmarker (zona 1 circulo 50,50;50  zona 2 rectangulo 100,0;100,100  zona 3 poligono 0,100;200,100;200,200;0,200)
$zresp = function(array $coords) { return function($q) use ($coords) { $r = []; foreach ($coords as $z => $c) { $r['c'.$q->get_right_choice_for($z)] = $c; } return $r; }; };
G('DM-01', 'ddmarker', '3 marcadores dentro de su zona => 1', fn() => mk('ddmarker', 'fox'), $zresp([1 => '50,50', 2 => '150,50', 3 => '100,150']), 'gradedright', 1.0);
G('DM-02', 'ddmarker', 'Uno fuera de zona => 2/3', fn() => mk('ddmarker', 'fox'), $zresp([1 => '50,50', 2 => '150,50', 3 => '500,500']), 'gradedpartial', 2 / 3);
G('DM-03', 'ddmarker', 'Todos fuera => 0', fn() => mk('ddmarker', 'fox'), $zresp([1 => '400,400', 2 => '410,410', 3 => '420,420']), 'gradedwrong', 0.0);
G('DM-04', 'ddmarker', 'Circulo: borde exacto (100,50) distancia = radio => dentro', fn() => mk('ddmarker', 'fox'), $zresp([1 => '100,50', 2 => '150,50', 3 => '100,150']), 'gradedright', 1.0);
G('DM-05', 'ddmarker', 'Circulo: (101,50) distancia 51 > radio => fuera', fn() => mk('ddmarker', 'fox'), $zresp([1 => '101,50', 2 => '150,50', 3 => '100,150']), 'gradedpartial', 2 / 3);
G('DM-06', 'ddmarker', 'Poligono: vertice (0,100) en el borde => dentro', fn() => mk('ddmarker', 'fox'), $zresp([1 => '50,50', 2 => '150,50', 3 => '0,100']), 'gradedright', 1.0);
G('DM-07', 'ddmarker', 'Poligono: (0,99) fuera', fn() => mk('ddmarker', 'fox'), $zresp([1 => '50,50', 2 => '150,50', 3 => '0,99']), 'gradedpartial', 2 / 3);
G('DM-08', 'ddmarker', 'Marcador extra (2 marcas para el mismo arrastre): 3 aciertos / max(3 zonas, 4 marcas) = 0.75', fn() => mk('ddmarker', 'fox'), function($q) { $r = []; $r['c'.$q->get_right_choice_for(1)] = '50,50;400,400'; $r['c'.$q->get_right_choice_for(2)] = '150,50'; $r['c'.$q->get_right_choice_for(3)] = '100,150'; return $r; }, 'gradedpartial', 0.75, ['note' => 'denominador max(zonas, arrastrados)']);
G('DM-09', 'ddmarker', 'Sin respuesta => gaveup', fn() => mk('ddmarker', 'fox'), null, 'gaveup', null);
// ---- ordering (6 items, gradingtype configurable); respuesta: B,A,C,D,E,F (swap de los 2 primeros)
$ordresp = function($perm) { return function($q) use ($perm) { $r = $q->get_correct_response(); $k = array_key_first($r); $items = explode(',', $r[$k]); $new = []; foreach ($perm as $i) { $new[] = $items[$i]; } return [$k => implode(',', $new)]; }; };
$ordq = function($gt) { return function() use ($gt) { $q = mk('ordering', 'moodle'); $q->gradingtype = $gt; return $q; }; };
G('OR-01', 'ordering', 'Orden correcto (tipo 4 relativo todos) => 1', $ordq(4), $ordresp([0, 1, 2, 3, 4, 5]), 'gradedright', 1.0);
G('OR-02', 'ordering', 'ABSOLUTE_POSITION (0): B,A,C,D,E,F => 4/6', $ordq(0), $ordresp([1, 0, 2, 3, 4, 5]), 'gradedpartial', 4 / 6);
G('OR-03', 'ordering', 'ALL_OR_NOTHING (-1): B,A,... => 0', $ordq(-1), $ordresp([1, 0, 2, 3, 4, 5]), 'gradedwrong', 0.0);
G('OR-04', 'ordering', 'NEXT_EXCLUDE_LAST (1): 3 de 5 pares => 0.6', $ordq(1), $ordresp([1, 0, 2, 3, 4, 5]), 'gradedpartial', 0.6);
G('OR-05', 'ordering', 'NEXT_INCLUDE_LAST (2): 4/6', $ordq(2), $ordresp([1, 0, 2, 3, 4, 5]), 'gradedpartial', 4 / 6, ['note' => 'incluye el ultimo (F acaba bien)']);
G('OR-06', 'ordering', 'ONE_PREVIOUS_AND_NEXT (3): 6/10 (calculado a mano)', $ordq(3), $ordresp([1, 0, 2, 3, 4, 5]), 'gradedpartial', 0.6);
G('OR-07', 'ordering', 'ALL_PREVIOUS_AND_NEXT (4): 28/30 (calculado a mano)', $ordq(4), $ordresp([1, 0, 2, 3, 4, 5]), 'gradedpartial', 28 / 30);
G('OR-08', 'ordering', 'LONGEST_ORDERED_SUBSET (5): LIS=5 => 5/6', $ordq(5), $ordresp([1, 0, 2, 3, 4, 5]), 'gradedpartial', 5 / 6);
G('OR-09', 'ordering', 'LONGEST_CONTIGUOUS_SUBSET (6): C,D,E,F => 4/6 (segun la nota "idem contigua")', $ordq(6), $ordresp([1, 0, 2, 3, 4, 5]), 'gradedpartial', 4 / 6);
G('OR-10', 'ordering', 'RELATIVE_TO_CORRECT (7): 28/30', $ordq(7), $ordresp([1, 0, 2, 3, 4, 5]), 'gradedpartial', 28 / 30);
G('OR-11', 'ordering', 'Orden inverso con ABSOLUTE: 0/6 => 0', $ordq(0), $ordresp([5, 4, 3, 2, 1, 0]), 'gradedwrong', 0.0);
run_case('OR-12', 'G/ordering', function($id) use ($ordq) {
    $r = qrun($ordq(0)(), 'deferredfeedback', [['finish']], 1.0);
    rec($id, 'G/ordering', 'Sin respuesta explicita + finish: is_gradable siempre true => estado graded* (no gaveup)', 'graded*', preg_match('/^graded/', $r['obs']['state']) ? 'graded*' : $r['obs']['state'], 'se califica la baraja inicial: f='.fmt($r['obs']['fraction']));
});
G('OR-13', 'ordering', 'LONGEST_ORDERED_SUBSET (5) con A,C,E,B,D,F: LIS=4 => 4/6', $ordq(5), $ordresp([0, 2, 4, 1, 3, 5]), 'gradedpartial', 4 / 6);
G('OR-14', 'ordering', 'LONGEST_CONTIGUOUS_SUBSET (6) con A,C,E,B,D,F: cadenas de posiciones correctas consecutivas (A,B | C,D | E,F) => 2/6', $ordq(6), $ordresp([0, 2, 4, 1, 3, 5]), 'gradedpartial', 2 / 6, ['note' => 'contiguo = valores consecutivos en el orden correcto (value == end+1), no adyacencia en la respuesta']);
G('OR-15', 'ordering', 'LONGEST_ORDERED_SUBSET (5) con orden inverso: LIS=1 se ignora (bestcount inicial 1) => 0, no 1/6', $ordq(5), $ordresp([5, 4, 3, 2, 1, 0]), 'gradedwrong', 0.0, ['note' => 'los subconjuntos de 1 elemento no cuentan']);
// ---- multianswer (cloze)
G('MA-01', 'multianswer', 'twosubq: ambas subpreguntas correctas', fn() => mk('multianswer', 'twosubq'), fn($q) => $q->get_correct_response(), 'gradedright', 1.0);
G('MA-02', 'multianswer', 'twosubq: solo la primera correcta (pesos 1 y 1) => 0.5', fn() => mk('multianswer', 'twosubq'), ['sub1_answer' => 'Owl', 'sub2_answer' => 0], 'gradedpartial', 0.5);
G('MA-03', 'multianswer', 'twosubq: ambas mal => gradedwrong', fn() => mk('multianswer', 'twosubq'), ['sub1_answer' => 'Dog', 'sub2_answer' => 0], 'gradedwrong', 0.0);
G('MA-04', 'multianswer', 'twosubq: una mal y otra sin contestar => gradedwrong (combine_states: wrong+gaveup)', fn() => mk('multianswer', 'twosubq'), ['sub1_answer' => 'Dog'], 'gradedwrong', 0.0);
G('MA-05', 'multianswer', 'fourmc: 4/4', fn() => mk('multianswer', 'fourmc'), fn($q) => $q->get_correct_response(), 'gradedright', 1.0);
G('MA-06', 'multianswer', 'fourmc: 2/4 => 0.5', fn() => mk('multianswer', 'fourmc'), function($q) { $r = $q->get_correct_response(); $i = 0; foreach ($r as $k => $v) { if ($i++ < 2) { $r[$k] = ($v + 1) % 2 == $v ? 0 : ($v == 0 ? 1 : 0); } } return $r; }, 'gradedpartial', 0.5);
G('MA-07', 'multianswer', 'fourmc: sin respuesta => gaveup', fn() => mk('multianswer', 'fourmc'), null, 'gaveup', null);

// ---- multianswer: gramatica cloze {peso:TIPO:alternativas}
run_case('CL-01', 'G/multianswer-cloze', function($id) {
    require_once($GLOBALS['CFG']->dirroot.'/question/type/multianswer/questiontype.php');
    $p = function($t) { $q = qtype_multianswer_extract_question(['text' => 'A '.$t.' B', 'format' => FORMAT_HTML]); return $q->options->questions[1]; };
    $s = $p('{1:MULTICHOICE:=Correcta#fb1~%50%Parcial#fb2~Mala#fb3}');
    rec($id, 'G/multianswer-cloze', 'MULTICHOICE: qtype/peso/single/layout/fracciones', 'multichoice/1/1/0/[1,0.5,0]', $s->qtype.'/'.$s->defaultmark.'/'.$s->single.'/'.$s->layout.'/'.json_encode(array_map('floatval', $s->fraction)), 'layout 0=desplegable');
    $s = $p('{2:NUMERICAL:=23.8:0.1#fbn~%50%23.8:2#fbm}');
    rec($id, 'G/multianswer-cloze', 'NUMERICAL: peso 2, dos respuestas con tolerancias 0.1 y 2, fracciones 1 y 0.5', 'numerical/2/[0.1,2]/[1,0.5]', $s->qtype.'/'.$s->defaultmark.'/'.json_encode(array_map('floatval', $s->tolerance)).'/'.json_encode(array_map('floatval', $s->fraction)));
    $s = $p('{1:SHORTANSWER:=casa#f~%50%*ca*}');
    rec($id, 'G/multianswer-cloze', 'SHORTANSWER: usecase=0, fracciones [1,0.5], comodin *ca* conservado', 'shortanswer/0/[1,0.5]/*ca*', $s->qtype.'/'.$s->usecase.'/'.json_encode(array_map('floatval', $s->fraction)).'/'.$s->answer[1]);
    $s = $p('{3:SAC:=Abc}');
    rec($id, 'G/multianswer-cloze', 'SAC (sensible a mayusculas): usecase=1, peso 3', 'shortanswer/1/3', $s->qtype.'/'.$s->usecase.'/'.$s->defaultmark);
    $s = $p('{1:MR:=a~=b~c}');
    rec($id, 'G/multianswer-cloze', 'MR (multirespuesta): single=0; dos correctas valen 0.5; la incorrecta resta -0.5', 'single=0 [0.5,0.5,-0.5]', 'single='.$s->single.' '.json_encode(array_map('floatval', $s->fraction)), 'trampa: las fracciones se REPARTEN al parsear');
    $s = $p('{1:MCH:=x~y\}z}');
    rec($id, 'G/multianswer-cloze', 'MCH horizontal con escape \\}: layout=2 y texto "y}z"', 'layout=2 y}z', 'layout='.$s->layout.' '.(is_array($s->answer[1]) ? $s->answer[1]['text'] : $s->answer[1]));
    $s = $p('{1:MCVS:=a~=b}');
    rec($id, 'G/multianswer-cloze', 'MCVS vertical barajado: layout=1, shuffleanswers=1', 'layout=1 shuffle=1', 'layout='.$s->layout.' shuffle='.$s->shuffleanswers);
    $s = $p('{:SA:=q}');
    rec($id, 'G/multianswer-cloze', 'Peso omitido {:SA:...} => defaultmark 1', 1, (float)$s->defaultmark);
    $s = $p('{1:NM:=5}');
    rec($id, 'G/multianswer-cloze', 'NM sin margen => tolerancia 0', 0.0, (float)$s->tolerance[0]);
});
// ---- essay
G('E-01', 'essay', 'Con texto + finish => needsgrading (fraccion null)', fn() => mk('essay', 'editor'), ['answer' => 'Mi ensayo', 'answerformat' => FORMAT_HTML], 'needsgrading', null);
G('E-02', 'essay', 'Vacio + finish => gaveup', fn() => mk('essay', 'editor'), ['answer' => '', 'answerformat' => FORMAT_HTML], 'gaveup', null);
G('E-03', 'essay', 'Sin respuesta => gaveup', fn() => mk('essay', 'editor'), null, 'gaveup', null);
run_case('E-04', 'G/essay', function($id) {
    foreach (['deferredfeedback', 'interactive', 'adaptive', 'immediatefeedback', 'deferredcbm'] as $b) { list($quba, $slot) = qstart(mk('essay', 'editor'), $b); rec($id, 'G/essay', "Comportamiento forzado con preferido $b", 'manualgraded', $quba->get_question_attempt($slot)->get_behaviour_name()); }
});
run_case('E-05', 'G/essay', function($id) {
    $q = mk('essay', 'editor'); rec($id, 'G/essay', 'get_correct_response() = null', 'null', fmt($q->get_correct_response()));
    $q = mk('essay', 'responsetemplate'); $tpl = $q->responsetemplate;
    rec($id, 'G/essay', 'is_same_response ignora el texto identico a la plantilla', 'true', fmt($q->is_same_response(['answer' => $tpl, 'answerformat' => 1], ['answer' => '', 'answerformat' => 1])));
    $q = mk('essay', 'editor'); $q->maxwordlimit = 3; $q->minwordlimit = 2; $q->responserequired = 1;
    rec($id, 'G/essay', 'maxwordlimit=3: 4 palabras => no completa', 'false', fmt($q->is_complete_response(['answer' => 'a b c d', 'answerformat' => 1])));
    rec($id, 'G/essay', 'maxwordlimit=3,min=2: 2 palabras => completa', 'true', fmt($q->is_complete_response(['answer' => 'a b', 'answerformat' => 1])));
    rec($id, 'G/essay', 'min=2: 1 palabra => no completa', 'false', fmt($q->is_complete_response(['answer' => 'a', 'answerformat' => 1])));
});
// ---- description
run_case('D-01', 'G/description', function($id) {
    $q = mk('description', 'info'); list($quba, $slot) = qstart($q); $qa = $quba->get_question_attempt($slot);
    rec($id, 'G/description', 'Comportamiento', 'informationitem', $qa->get_behaviour_name());
    rec($id, 'G/description', 'Estado inicial', 'todo', (string)$qa->get_state());
    rec($id, 'G/description', 'get_expected_data() vacio', '[]', fmt($quba->get_question($slot)->get_expected_data()));
    $quba->finish_all_questions(); rec($id, 'G/description', 'finish => finished, fraccion null', 'finished/null', (string)$qa->get_state().'/'.fmt($qa->get_fraction()));
    rec($id, 'G/description', 'maxmark de un description anadido con maxmark 1 => get_max_mark()', 1, (float)$qa->get_max_mark(), 'el slot conserva maxmark aunque no puntua');
});
// ---- random / missingtype / randomsamatch (marcadores)
run_case('RM-01', 'G/random', function($id) {
    $t = question_bank::get_qtype('random', false); rec($id, 'G/random', 'menu_name() === false (no se crea desde la UI)', 'false', fmt($t->menu_name()));
    $t = question_bank::get_qtype('missingtype', false); rec($id, 'G/missingtype', 'menu_name() === false', 'false', fmt($t->menu_name()));
    rec($id, 'G/missingtype', 'missingtype can_analyse_responses() === false', 'false', fmt($t->can_analyse_responses()));
    $d = question_bank::get_qtype('description'); rec($id, 'G/description', 'description can_analyse_responses() === false', 'false', fmt($d->can_analyse_responses()));
    $m = question_bank::get_qtype('multianswer'); rec($id, 'G/multianswer', 'multianswer can_analyse_responses() === false', 'false', fmt($m->can_analyse_responses()));
    $r = question_bank::get_qtype('randomsamatch'); rec($id, 'G/randomsamatch', 'randomsamatch can_analyse_responses() === false', 'false', fmt($r->can_analyse_responses()));
    $t = question_bank::get_qtype('random', false); rec($id, 'G/random', 'random can_analyse_responses()', 'false', fmt($t->can_analyse_responses()));
    $inst = array_keys(core_component::get_plugin_list('qtype')); sort($inst);
    rec($id, 'G/inventario', 'Plugins qtype instalados (19 esperados)', 19, count($inst), implode(',', $inst));
});
run_case('RM-02', 'G/randomsamatch', function($id) {
    $g = [];
    foreach (['truefalse', 'multichoice', 'shortanswer', 'numerical'] as $t) { $g[$t] = question_bank::get_qtype($t)->get_random_guess_score((object)['options' => (object)['answers' => [1 => (object)['fraction' => 1], 2 => (object)['fraction' => 0], 3 => (object)['fraction' => 0]], 'single' => 1]]); }
    $tf = question_bank::get_qtype('truefalse')->get_random_guess_score((object)['id' => 1]);
    rec($id, 'G/truefalse', 'get_random_guess_score = 0.5', 0.5, $tf);
    $mcs = question_bank::get_qtype('multichoice')->get_random_guess_score((object)['options' => (object)['answers' => [(object)['fraction' => 1], (object)['fraction' => 0], (object)['fraction' => 0]], 'single' => 1]]);
    rec($id, 'G/multichoice', 'get_random_guess_score simple (1,0,0) = media = 1/3', 1 / 3, $mcs);
    $mcm = question_bank::get_qtype('multichoice')->get_random_guess_score((object)['options' => (object)['answers' => [(object)['fraction' => 0.5], (object)['fraction' => 0.5]], 'single' => 0]]);
    rec($id, 'G/multichoice', 'get_random_guess_score multi = null', 'null', fmt($mcm));
    $sa = question_bank::get_qtype('shortanswer')->get_random_guess_score((object)['options' => (object)['answers' => [(object)['answer' => 'a', 'fraction' => 1], (object)['answer' => '*', 'fraction' => 0.25]]]]);
    rec($id, 'G/shortanswer', 'get_random_guess_score = fraccion de "*" (0.25)', 0.25, $sa);
});

// ================================================================= GRUPO B: COMPORTAMIENTOS
function sa_hints($n = 2, $pen = 0.3333333) { return function() use ($n, $pen) { $q = f_sa([['frog', 1.0], ['toad', 0.8], ['*', 0.0]])(); $q->penalty = $pen; $q->hints = []; for ($i = 1; $i <= $n; $i++) { $q->hints[] = new question_hint($i, "pista $i", FORMAT_HTML); } return $q; }; }
/** Caso de comportamiento con traza de estados. $exptrace puede ser null (solo informativo) o string 'todo>complete>gradedpartial'. */
function B($id, $beh, $desc, $qf, array $steps, $exptrace, $expfrac, $o = []) {
    run_case($id, 'B/'.$beh, function($id) use ($beh, $desc, $qf, $steps, $exptrace, $expfrac, $o) {
        $r = qrun($qf(), $beh, $steps, $o['maxmark'] ?? 1.0);
        $obs = implode('>', $r['trace']); $f = $r['obs']['fraction'];
        $ok = ($exptrace === null || $exptrace === $obs) && (!array_key_exists('nofrac', $o)) && (($expfrac === 'skip') || (is_null($expfrac) && is_null($f)) || (!is_null($expfrac) && !is_null($f) && abs($expfrac - $f) < TOL));
        if (array_key_exists('nofrac', $o)) { $ok = ($exptrace === null || $exptrace === $obs); }
        rec($id, 'B/'.$beh, $desc, ($exptrace ?? '(libre)').' | f='.fmt($expfrac), $obs.' | f='.fmt($f).(isset($o['extra']) ? ' | '.$o['extra']($r) : ''), ($o['note'] ?? '').($r['err'] ? ' ERR:'.$r['err'] : ''), $ok);
    });
}
$A = fn($x) => ['answer' => $x];
// deferredfeedback
B('DF-01', 'deferredfeedback', 'save toad -> complete; finish -> gradedpartial 0.8', sa_hints(), [['save', $A('toad')], ['finish']], 'todo>complete>gradedpartial', 0.8);
B('DF-02', 'deferredfeedback', 'save vacio -> todo; finish -> gaveup', sa_hints(), [['save', $A('')], ['finish']], 'todo>todo>gaveup', null);
B('DF-03', 'deferredfeedback', 'save frog, save newt, finish: gana la ultima respuesta guardada', sa_hints(), [['save', $A('frog')], ['save', $A('newt')], ['finish']], 'todo>complete>complete>gradedwrong', 0.0);
B('DF-04', 'deferredfeedback', 'match: 1 stem contestado -> invalid; finish -> gradedpartial', fn() => mk('match', 'foursubq'), [['save', function($q) { $r = $q->get_correct_response(); $k = array_key_first($r); return [$k => $r[$k]]; }], ['finish']], 'todo>invalid>gradedpartial', 0.25);
B('DF-05', 'deferredfeedback', 'save tras finish se descarta (estado y fraccion no cambian)', sa_hints(), [['save', $A('toad')], ['finish'], ['save', $A('frog')]], 'todo>complete>gradedpartial>gradedpartial', 0.8);
B('DF-06', 'deferredfeedback', 'guardar la misma respuesta dos veces no crea paso nuevo (num_steps)', sa_hints(), [['save', $A('toad')], ['save', $A('toad')]], 'todo>complete>complete', 'skip', ['extra' => fn($r) => 'steps='.$r['obs']['steps']]);
B('DF-07', 'deferredfeedback', 'finish + comentario manual 0.5 sobre gradedright => mangrpartial', sa_hints(), [['save', $A('frog')], ['finish'], ['manual', 0.5]], 'todo>complete>gradedright>mangrpartial', 0.5);
B('DF-08', 'deferredfeedback', 'gaveup + comentario sin nota => mangaveup (fraccion null)', sa_hints(), [['finish'], ['manual', null, 'sin nota']], 'todo>gaveup>mangaveup', null);
B('DF-09', 'deferredfeedback', 'comentario manual con nota fuera de rango (2 > maxmark 1) => excepcion', sa_hints(), [['save', $A('frog')], ['finish'], ['manual', 2.0]], 'todo>complete>gradedright>gradedright', 1.0, ['note' => 'la excepcion se registra en ERR']);
// immediatefeedback
B('IF-01', 'immediatefeedback', 'save frog -> todo (complete degradado); submit -> gradedright', sa_hints(), [['save', $A('frog')], ['submit', $A('frog')]], 'todo>todo>gradedright', 1.0);
B('IF-02', 'immediatefeedback', 'submit newt -> gradedwrong y se bloquea; save frog posterior ignorado', sa_hints(), [['submit', $A('newt')], ['save', $A('frog')]], 'todo>gradedwrong>gradedwrong', 0.0);
B('IF-03', 'immediatefeedback', 'submit vacio -> invalid; luego submit toad -> gradedpartial 0.8 (sin penalizacion)', sa_hints(), [['submit', $A('')], ['submit', $A('toad')]], 'todo>invalid>gradedpartial', 0.8);
B('IF-04', 'immediatefeedback', 'submit toad y luego finish: fraccion estable 0.8', sa_hints(), [['submit', $A('toad')], ['finish']], 'todo>gradedpartial>gradedpartial', 0.8);
B('IF-05', 'immediatefeedback', 'finish sin responder -> gaveup', sa_hints(), [['finish']], 'todo>gaveup', null);
// interactive (3 intentos = 2 pistas + 1; penalty 1/3)
B('INT-01', 'interactive', 'frog al primer intento => gradedright 1', sa_hints(), [['submit', $A('frog')]], 'todo>gradedright', 1.0);
B('INT-02', 'interactive', 'newt, tryagain, frog => 1-1*penalty = 0.6666667', sa_hints(), [['submit', $A('newt')], ['tryagain'], ['submit', $A('frog')]], 'todo>todo>todo>gradedright', 1 - 0.3333333, ['extra' => fn($r) => 'triesleft='.$r['quba']->get_question_attempt($r['slot'])->get_last_behaviour_var('_triesleft')]);
B('INT-03', 'interactive', 'newt, newt, frog => 1-2*penalty = 0.3333334 (penalizacion creciente)', sa_hints(), [['submit', $A('newt')], ['tryagain'], ['submit', $A('newt')], ['tryagain'], ['submit', $A('frog')]], 'todo>todo>todo>todo>todo>gradedright', 1 - 2 * 0.3333333);
B('INT-04', 'interactive', 'tres fallos: tercer intento agota => gradedwrong 0', sa_hints(), [['submit', $A('newt')], ['tryagain'], ['submit', $A('newt')], ['tryagain'], ['submit', $A('newt')]], 'todo>todo>todo>todo>todo>gradedwrong', 0.0);
B('INT-05', 'interactive', 'toad (parcial) x3: 0.8 - 2*penalty = 0.1333334 en el ultimo intento', sa_hints(), [['submit', $A('toad')], ['tryagain'], ['submit', $A('toad')], ['tryagain'], ['submit', $A('toad')]], 'todo>todo>todo>todo>todo>gradedpartial', 0.8 - 2 * 0.3333333);
B('INT-06', 'interactive', 'newt, tryagain, save frog, finish => califica con 1 intento gastado: 0.6666667', sa_hints(), [['submit', $A('newt')], ['tryagain'], ['save', $A('frog')], ['finish']], 'todo>todo>todo>todo>gradedright', 1 - 0.3333333);
B('INT-07', 'interactive', 'finish sin responder => gaveup', sa_hints(), [['finish']], 'todo>gaveup', null);
B('INT-08', 'interactive', 'submit vacio => invalid (no consume intento)', sa_hints(), [['submit', $A('')]], 'todo>invalid', 'skip', ['extra' => fn($r) => 'triesleft='.$r['quba']->get_question_attempt($r['slot'])->get_last_behaviour_var('_triesleft')]);
B('INT-09', 'interactive', 'penalty 0.5, 4 intentos (3 pistas): acierta en el 4o => max(0, 1-3*0.5) = 0, estado?', sa_hints(3, 0.5), [['submit', $A('newt')], ['tryagain'], ['submit', $A('newt')], ['tryagain'], ['submit', $A('newt')], ['tryagain'], ['submit', $A('frog')]], 'todo>todo>todo>todo>todo>todo>todo>gradedright', 0.0, ['note' => 'trampa: estado gradedright con fraccion 0']);
B('INT-10', 'interactive', 'multichoice single (1 pista => 2 intentos): mal, tryagain, bien => 0.6666667', function() { $q = f_mc_single([1, 0, 0])(); $q->hints = [new question_hint_with_parts(1, 'p', FORMAT_HTML, true, true)]; return $q; }, [['submit', ['answer' => 1]], ['tryagain'], ['submit', ['answer' => 0]]], 'todo>todo>todo>gradedright', 1 - 0.3333333);
B('INT-11', 'interactive', 'Pregunta SIN pistas: 1 solo intento; submit incorrecto => gradedwrong directo', function() { $q = f_sa([['frog', 1.0], ['*', 0.0]])(); $q->hints = []; return $q; }, [['submit', $A('newt')]], 'todo>gradedwrong', 0.0);
// interactivecountback (match con 1 pista)
$matchh = function() { $q = mk('match', 'foursubq'); $q->hints = [new question_hint_with_parts(1, 'h', FORMAT_HTML, false, false)]; return $q; };
run_case('ICB-01', 'B/interactivecountback', function($id) use ($matchh) {
    $q = $matchh(); list($quba, $slot) = qstart($q, 'interactive'); rec($id, 'B/interactivecountback', 'match + preferido interactive => comportamiento elegido', 'interactivecountback', $quba->get_question_attempt($slot)->get_behaviour_name());
    $half = function($q) { $r = $q->get_correct_response(); $i = 0; foreach ($r as $k => $v) { if ($i++ < 2) { $r[$k] = alt($v, count($q->choices)); } } return $r; };
    $r = qrun($matchh(), 'interactive', [['submit', $half], ['tryagain'], ['submit', fn($q) => $q->get_correct_response()]], 1.0);
    rec($id, 'B/interactivecountback', '2 stems fallan 1a vez, luego todos bien => (2*1 + 2*(1-0.3333333))/4 = 0.8333333 (countback)', 0.8333333, $r['obs']['fraction'], 'interactive normal daria 0.6666667', abs($r['obs']['fraction'] - 0.8333333) < TOL);
    $r2 = qrun($matchh(), 'interactive', [['submit', fn($q) => $q->get_correct_response()]], 1.0);
    rec($id, 'B/interactivecountback', 'Acierta todo al primer intento => 1', 1.0, $r2['obs']['fraction']);
    foreach (['gapselect', 'ddwtos', 'ddimageortext', 'multianswer', 'ddmarker', 'ordering', 'calculated', 'multichoice', 'shortanswer', 'numerical', 'truefalse', 'essay'] as $t) {
        $w = ['ddimageortext' => 'fox', 'calculated' => 'sum', 'gapselect' => 'fox', 'ddwtos' => 'fox', 'multianswer' => 'twosubq', 'ddmarker' => 'fox', 'ordering' => 'moodle', 'multichoice' => null, 'shortanswer' => 'frogtoad', 'numerical' => 'pi', 'truefalse' => 'true', 'essay' => 'editor'][$t];
        $q = $t == 'multichoice' ? test_question_maker::make_a_multichoice_single_question() : mk($t, $w); list($quba, $slot) = qstart($q, 'interactive');
        rec($id, 'B/interactivecountback', "Preferido interactive con $t => comportamiento", in_array($t, ['gapselect', 'ddwtos', 'ddimageortext', 'multianswer', 'ddmarker']) ? 'interactivecountback' : ($t == 'essay' ? 'manualgraded' : 'interactive'), $quba->get_question_attempt($slot)->get_behaviour_name(), 'depende de ser question_graded_automatically_with_countback');
    }
});
// adaptive
B('AD-01', 'adaptive', 'newt (0), frog (1-1*pen=0.6667), toad (no baja): finish => 0.6666667', sa_hints(), [['submit', $A('newt')], ['submit', $A('frog')], ['submit', $A('toad')], ['finish']], 'todo>todo>complete>complete>gradedpartial', 1 - 0.3333333);
B('AD-02', 'adaptive', 'frog al primer submit => fraccion 1, no se cierra hasta finish', sa_hints(), [['submit', $A('frog')]], 'todo>complete', 1.0);
B('AD-03', 'adaptive', 'misma respuesta enviada dos veces => no crea paso (DISCARD)', sa_hints(), [['submit', $A('newt')], ['submit', $A('newt')]], 'todo>todo>todo', 0.0, ['extra' => fn($r) => 'steps='.$r['obs']['steps']]);
B('AD-04', 'adaptive', 'solo save frog + finish => califica la guardada: 1', sa_hints(), [['save', $A('frog')], ['finish']], 'todo>todo>gradedright', 1.0);
B('AD-05', 'adaptive', 'submit vacio => invalid', sa_hints(), [['submit', $A('')]], 'todo>invalid', 'skip');
B('AD-06', 'adaptive', 'finish sin responder => gaveup con fraccion 0 (no null)', sa_hints(), [['finish']], 'todo>gaveup', 0.0);
B('AD-07', 'adaptive', 'frog, newt: nota = maximo historico 1 (no baja)', sa_hints(), [['submit', $A('frog')], ['submit', $A('newt')], ['finish']], 'todo>complete>complete>gradedright', 1.0, ['note' => 'trampa: el estado final sigue la ultima respuesta cruda; la fraccion es el maximo historico']);
B('AD-08', 'adaptive', 'newt, toad: 0.8 - 1*0.3333333 = 0.4666667', sa_hints(), [['submit', $A('newt')], ['submit', $A('toad')], ['finish']], 'todo>todo>todo>gradedpartial', 0.8 - 0.3333333);
B('ADN-01', 'adaptivenopenalty', 'newt, toad => 0.8 (sin penalizacion)', sa_hints(), [['submit', $A('newt')], ['submit', $A('toad')], ['finish']], 'todo>todo>todo>gradedpartial', 0.8);
B('ADN-02', 'adaptivenopenalty', 'newt, toad, frog, toad => maximo 1', sa_hints(), [['submit', $A('newt')], ['submit', $A('toad')], ['submit', $A('frog')], ['submit', $A('toad')], ['finish']], 'todo>todo>todo>complete>complete>gradedright', 1.0, ['note' => 'trampa: estado final = ultima respuesta cruda (toad parcial)']);
// CBM
$cbm = fn($ans, $c) => $c === null ? $A($ans) : ['answer' => $ans, '-certainty' => $c];
foreach ([['frog', 3, 3.0], ['newt', 3, -6.0], ['frog', 2, 2.0], ['newt', 2, -2.0], ['frog', 1, 1.0], ['newt', 1, 0.0], ['toad', 3, 2.4], ['toad', 2, 1.6]] as $k => $c) {
    B('DC-0'.($k + 1), 'deferredcbm', "{$c[0]} con certeza {$c[1]} => fraccion {$c[2]}", sa_hints(), [['save', $cbm($c[0], $c[1])], ['finish']], 'todo>complete>'.($c[0] == 'frog' ? 'gradedright' : ($c[0] == 'newt' ? 'gradedwrong' : 'gradedpartial')), $c[2], ['extra' => fn($r) => 'estado final='.$r['obs']['state']]);
}
B('DC-09', 'deferredcbm', 'frog SIN certeza (save) + finish: certeza asumida', sa_hints(), [['save', $cbm('frog', null)], ['finish']], 'todo>invalid>gradedright', 1.0, ['note' => 'certeza ausente en finish => _assumedcertainty = 1 (baja): 1*1', 'extra' => fn($r) => 'f='.fmt($r['obs']['fraction']).' certeza='.fmt($r['quba']->get_question_attempt($r['slot'])->get_last_behaviour_var('certainty')).' asumida='.fmt($r['quba']->get_question_attempt($r['slot'])->get_last_behaviour_var('_assumedcertainty'))]);
B('DC-10', 'deferredcbm', 'save frog sin certeza => invalid (gradable pero incompleta)', sa_hints(), [['save', $cbm('frog', null)]], 'todo>invalid', 'skip');
run_case('DC-11', 'B/deferredcbm', function($id) {
    list($quba, $slot) = qstart(sa_hints()(), 'deferredcbm'); $qa = $quba->get_question_attempt($slot);
    rec($id, 'B/deferredcbm', 'get_max_fraction() = 3', 3.0, (float)$qa->get_max_fraction()); rec($id, 'B/deferredcbm', 'get_min_fraction() = -6', -6.0, (float)$qa->get_min_fraction());
    list($quba, $slot) = qstart(sa_hints()(), 'immediatecbm'); $qa = $quba->get_question_attempt($slot);
    rec($id, 'B/immediatecbm', 'get_max_fraction() = 3', 3.0, (float)$qa->get_max_fraction()); rec($id, 'B/immediatecbm', 'get_min_fraction() = -6', -6.0, (float)$qa->get_min_fraction());
});
B('IC-01', 'immediatecbm', 'submit frog + certeza 2 => gradedright, fraccion 2', sa_hints(), [['submit', $cbm('frog', 2)]], 'todo>gradedright', 2.0);
B('IC-02', 'immediatecbm', 'submit frog SIN certeza => invalid', sa_hints(), [['submit', $cbm('frog', null)]], 'todo>invalid', 'skip');
B('IC-03', 'immediatecbm', 'submit newt + certeza 3 => -6', sa_hints(), [['submit', $cbm('newt', 3)]], 'todo>gradedwrong', -6.0);
// manualgraded
B('MG-01', 'manualgraded', 'shortanswer: save frog + finish => needsgrading (no autocalifica)', sa_hints(), [['save', $A('frog')], ['finish']], 'todo>complete>needsgrading', null);
B('MG-02', 'manualgraded', 'finish sin respuesta => gaveup', sa_hints(), [['finish']], 'todo>gaveup', null);
B('MG-03', 'manualgraded', 'needsgrading + nota 0.8 => mangrpartial', sa_hints(), [['save', $A('frog')], ['finish'], ['manual', 0.8]], 'todo>complete>needsgrading>mangrpartial', 0.8);
B('MG-04', 'manualgraded', 'nota 1 => mangrright', sa_hints(), [['save', $A('frog')], ['finish'], ['manual', 1.0]], 'todo>complete>needsgrading>mangrright', 1.0);
B('MG-05', 'manualgraded', 'nota 0 => mangrwrong', sa_hints(), [['save', $A('frog')], ['finish'], ['manual', 0.0]], 'todo>complete>needsgrading>mangrwrong', 0.0);
B('MG-06', 'manualgraded', 'nota 3 con maxmark 2 (fuera de rango) => excepcion y sigue needsgrading', sa_hints(), [['save', $A('frog')], ['finish'], ['manual', 3.0]], 'todo>complete>needsgrading>needsgrading', null, ['maxmark' => 2.0]);
B('MG-07', 'manualgraded', 'essay: comentario sin nota sobre needsgrading => estado', fn() => mk('essay', 'editor'), [['save', ['answer' => 'x', 'answerformat' => 1]], ['finish'], ['manual', null, 'visto']], 'todo>complete>needsgrading>needsgrading', null, ['note' => 'informativo: comentario sin nota no sale de needsgrading']);
// informationitem
B('II-01', 'informationitem', 'description: save => se descarta (sigue todo)', fn() => mk('description', 'info'), [['save', ['answer' => 'x']]], 'todo>todo', null);
B('II-02', 'informationitem', 'seen => complete', fn() => mk('description', 'info'), [['seen']], 'todo>complete', null);
B('II-03', 'informationitem', 'finish => finished (fraccion null)', fn() => mk('description', 'info'), [['finish']], 'todo>finished', null);
B('II-04', 'informationitem', 'comentario con nota => excepcion (no se puede calificar)', fn() => mk('description', 'info'), [['finish'], ['manual', 1.0]], 'todo>finished>finished', null);
// totales y mezcla
run_case('T-01', 'T/total', function($id) {
    $quba = question_engine::make_questions_usage_by_activity('core_question', context_system::instance()); $quba->set_preferred_behaviour('deferredfeedback');
    $s1 = $quba->add_question(mk('truefalse', 'true'), 2); $s2 = $quba->add_question(f_sa([['frog', 1.0], ['toad', 0.8], ['*', 0]])(), 3); $s3 = $quba->add_question(mk('description', 'info'), 0); $s4 = $quba->add_question(mk('essay', 'editor'), 5);
    $quba->start_all_questions();
    $quba->process_all_actions(time(), [ 'slots' => "$s1,$s2,$s4", $quba->get_field_prefix($s1).':sequencecheck' => 1, $quba->get_field_prefix($s1).'answer' => 1,
        $quba->get_field_prefix($s2).':sequencecheck' => 1, $quba->get_field_prefix($s2).'answer' => 'toad', $quba->get_field_prefix($s4).':sequencecheck' => 1, $quba->get_field_prefix($s4).'answer' => 'texto', $quba->get_field_prefix($s4).'answerformat' => 1]);
    $quba->finish_all_questions();
    rec($id, 'T/total', 'get_total_mark() mientras hay un ensayo needsgrading => null (no 4.4)', 'null', fmt($quba->get_total_mark()), 'el total solo existe cuando todas las notas estan calificadas');
    rec($id, 'T/total', 'get_question_attempt(essay)->get_state() = needsgrading', 'needsgrading', (string)$quba->get_question_attempt($s4)->get_state());
    rec($id, 'T/total', 'maxmark del slot description = 0 y mark null', '0/null', fmt((float)$quba->get_question_attempt($s3)->get_max_mark()).'/'.fmt($quba->get_question_mark($s3)));
    $quba->manual_grade($s4, 'ok', 4.0, FORMAT_HTML);
    rec($id, 'T/total', 'Tras calificar el ensayo 4/5 => total 8.4', 8.4, $quba->get_total_mark());
    rec($id, 'T/total', 'Estado ensayo => mangrpartial', 'mangrpartial', (string)$quba->get_question_attempt($s4)->get_state());
});



// ================================================================= GRUPO S: ESTADOS, UMBRALES, ARQUETIPOS
G('MCS-06', 'multichoice', 'Umbral: fraccion 0.9999995 (> 0.999999) => gradedright', f_mc_single([0.9999995, 0, 0]), ['answer' => 0], 'gradedright', 0.9999995);
G('MCS-07', 'multichoice', 'Umbral: fraccion 0.999998 (< 0.999999) => gradedpartial', f_mc_single([0.999998, 0, 0]), ['answer' => 0], 'gradedpartial', 0.999998);
G('MCS-08', 'multichoice', 'Umbral: fraccion 0.0000005 (< 0.000001) => gradedwrong', f_mc_single([1, 0.0000005, 0]), ['answer' => 1], 'gradedwrong', 0.0000005);
G('MCS-09', 'multichoice', 'Umbral: fraccion 0.000002 (> 0.000001) => gradedpartial', f_mc_single([1, 0.000002, 0]), ['answer' => 1], 'gradedpartial', 0.000002);
run_case('S-01', 'S/estados', function($id) {
    // [is_active, is_finished, is_graded, is_commented] segun la tabla 4.1 de la nota
    $tab = ['todo' => [1, 0, 0, 0], 'invalid' => [1, 0, 0, 0], 'complete' => [1, 0, 0, 0], 'needsgrading' => [0, 1, 0, 0], 'finished' => [0, 1, 0, 0], 'gaveup' => [0, 1, 0, 0],
        'gradedwrong' => [0, 1, 1, 0], 'gradedpartial' => [0, 1, 1, 0], 'gradedright' => [0, 1, 1, 0], 'manfinished' => [0, 1, 0, 1], 'mangaveup' => [0, 1, 0, 1],
        'mangrwrong' => [0, 1, 1, 1], 'mangrpartial' => [0, 1, 1, 1], 'mangrright' => [0, 1, 1, 1]];
    foreach ($tab as $name => $exp) { $st = question_state::get($name); $obs = [(int)$st->is_active(), (int)$st->is_finished(), (int)$st->is_graded(), (int)$st->is_commented()];
        rec($id, 'S/estados', "Predicados de '$name' [activo,terminado,calificado,comentado]", implode(',', $exp), implode(',', $obs)); }
    $e = []; foreach (['notstarted', 'unprocessed', 'todo', 'invalid', 'complete', 'needsgrading', 'finished', 'gaveup', 'gradedwrong', 'gradedpartial', 'gradedright', 'manfinished', 'mangaveup', 'mangrwrong', 'mangrpartial', 'mangrright'] as $n) { $e[] = question_state::get($n) ? 1 : 0; }
    rec($id, 'S/estados', 'Existen exactamente los 16 estados nombrados en la nota', 16, array_sum($e));
    foreach ([['todo', 0.5, 'mangrpartial'], ['needsgrading', 1.0, 'mangrright'], ['gradedwrong', 0.0, 'mangrwrong'], ['finished', null, 'manfinished'], ['gaveup', null, 'mangaveup'], ['gaveup', 0.5, 'mangrpartial']] as $c) {
        try { $o = (string)question_state::get($c[0])->corresponding_commented_state($c[1]); } catch (\Throwable $e) { $o = 'EXCEPCION'; }
        rec($id, 'S/estados', "corresponding_commented_state: {$c[0]} con fraccion ".fmt($c[1]), $c[2], $o); }
});
run_case('S-02', 'S/arquetipos', function($id) {
    $a = array_keys(question_engine::get_archetypal_behaviours()); sort($a);
    rec($id, 'S/arquetipos', 'Comportamientos arquetipicos (8)', 'adaptive,adaptivenopenalty,deferredcbm,deferredfeedback,immediatecbm,immediatefeedback,interactive,manualgraded', implode(',', $a));
    $all = array_keys(core_component::get_plugin_list('qbehaviour')); sort($all);
    rec($id, 'S/arquetipos', 'Plugins qbehaviour instalados (11)', 'adaptive,adaptivenopenalty,deferredcbm,deferredfeedback,immediatecbm,immediatefeedback,informationitem,interactive,interactivecountback,manualgraded,missing', implode(',', $all));
    rec($id, 'S/arquetipos', 'MARK_TOLERANCE = 5e-8', '5.0E-8', (string)question_utils::MARK_TOLERANCE);
});

// ================================================================= GRUPO V: VERSIONADO, QUIZ, ALEATORIAS, PERSISTENCIA (BD real)
require_once($CFG->libdir.'/testing/generator/lib.php');
require_once($CFG->dirroot.'/mod/quiz/locallib.php');
use core_question\local\bank\question_version_status;

function qe_setup() {
    global $DB, $CFG;
    $g = new testing_data_generator(); $qg = $g->get_plugin_generator('core_question');
    $course = $DB->get_record('course', ['shortname' => 'LIVE_qe_motor']);
    if (!$course) { $course = create_course((object)['fullname' => 'LIVE qe motor de preguntas', 'shortname' => 'LIVE_qe_motor', 'category' => 1, 'format' => 'topics']); }
    // Limpia lo creado por ejecuciones anteriores (solo dentro de MI curso).
    foreach (get_fast_modinfo($course)->get_cms() as $cm) { course_delete_module($cm->id, true); }
    $user = $DB->get_record('user', ['username' => 'qe_student1']);
    if (!$user) { $user = $g->create_user(['username' => 'qe_student1', 'firstname' => 'QE', 'lastname' => 'Student1', 'email' => 'qe_student1@example.com']); }
    if (!$DB->record_exists('user_enrolments', ['userid' => $user->id, 'enrolid' => (int)$DB->get_field('enrol', 'id', ['courseid' => $course->id, 'enrol' => 'manual'])])) { $g->enrol_user($user->id, $course->id, 'student'); }
    $qbank = $g->create_module('qbank', ['course' => $course->id, 'name' => 'qe banco '.date('His')]);
    $bctx = context_module::instance($qbank->cmid);
    $top = question_get_top_category($bctx->id, true);
    $cat = $qg->create_question_category(['contextid' => $bctx->id, 'parent' => $top->id, 'name' => 'qe categoria hija']);
    return [$g, $qg, $course, $user, $qbank, $bctx, $top, $cat];
}
/** Equivalente a core_question_generator::create_question/update_question sin arrastrar PHPUnit. $existing = fila question previa => crea nueva version. */
function qe_create_question($qtype, $which, array $overrides, $existing = null) {
    global $DB;
    $question = $existing ? clone($existing) : (object)['qtype' => $qtype, 'createdby' => 0, 'idnumber' => null, 'status' => question_version_status::QUESTION_STATUS_READY];
    $fromform = (object)array_merge((array)$question, (array)test_question_maker::get_question_form_data($qtype, $which), $overrides);
    $fromform->status = $fromform->status ?? $question->status;
    $question = question_bank::get_qtype($qtype)->save_question($question, $fromform);
    $qv = $DB->get_record('question_versions', ['questionid' => $question->id], '*', MUST_EXIST);
    $question->versionid = $qv->id; $question->questionbankentryid = $qv->questionbankentryid; $question->version = $qv->version; $question->status = $qv->status;
    return $question;
}
function qe_mkquiz($g, $course, $name, $extra = []) {
    return $g->create_module('quiz', ['course' => $course->id, 'name' => $name, 'preferredbehaviour' => 'deferredfeedback', 'grade' => 10, 'sumgrades' => 0, 'attempts' => 0] + $extra);
}
function qe_attempt($quiz, $user, $n, $answers = null, $finish = true) {
    $quizobj = \mod_quiz\quiz_settings::create($quiz->id, $user->id);
    $last = null; global $DB;
    $prev = $DB->get_records('quiz_attempts', ['quiz' => $quiz->id, 'userid' => $user->id], 'attempt DESC', '*', 0, 1); if ($prev) { $last = reset($prev); }
    $attempt = quiz_prepare_and_start_new_attempt($quizobj, $n, $last, false, [], [], $user->id);
    $ao = \mod_quiz\quiz_attempt::create($attempt->id);
    if ($answers !== null) { $ao->process_submitted_actions(time(), false, $answers); }
    if ($finish) { $ao->process_submit(time(), false); $ao->process_grade_submission(time()); $ao = \mod_quiz\quiz_attempt::create($attempt->id); }
    return $ao;
}
function qe_post($ao, $slot, array $data) {
    $prefix = 'q'.$ao->get_uniqueid().':'.$slot.'_';
    $full = ['slots' => $slot, $prefix.':sequencecheck' => $ao->get_question_attempt($slot)->get_sequence_check_count()];
    foreach ($data as $k => $v) { $full[$prefix.$k] = $v; }
    return $full;
}
function qe_attempt_qids($attemptid) {
    global $DB;
    return $DB->get_fieldset_sql("SELECT qa.questionid FROM {question_attempts} qa JOIN {quiz_attempts} quiza ON quiza.uniqueid = qa.questionusageid WHERE quiza.id = ? ORDER BY qa.slot", [$attemptid]);
}
if (!$filter || preg_match('/'.$filter.'/i', 'V- V/ versionado quiz persistencia')) { try {
    list($g, $qg, $course, $user, $qbank, $bctx, $top, $cat) = qe_setup();
    $gid = 'V/setup';
    rec('V-00', $gid, 'Categoria de las preguntas es HIJA de top (no top directo)', 'true', fmt($cat->parent == $top->id && $cat->id != $top->id), 'qbank cm '.$qbank->cmid.' ctx '.$bctx->id.' cat '.$cat->id);
    // --- pregunta v1 (multichoice una respuesta, barajada)
    $mcform = function($text, $correctidx = 0) use ($cat) { return ['name' => 'QE multichoice', 'questiontext' => ['text' => $text, 'format' => FORMAT_HTML], 'single' => 1, 'shuffleanswers' => 1, 'answernumbering' => 'abc',
        'answer' => [['text' => 'Alfa', 'format' => 1], ['text' => 'Beta', 'format' => 1], ['text' => 'Gamma', 'format' => 1], ['text' => 'Delta', 'format' => 1]],
        'fraction' => array_map(fn($i) => $i == $correctidx ? 1.0 : 0.0, range(0, 3)), 'feedback' => array_fill(0, 4, ['text' => '', 'format' => 1]),
        'correctfeedback' => ['text' => 'ok', 'format' => 1], 'partiallycorrectfeedback' => ['text' => 'parcial', 'format' => 1], 'incorrectfeedback' => ['text' => 'mal', 'format' => 1], 'penalty' => 0.3333333, 'defaultmark' => 1,
        'category' => $cat->id]; };
    $q1 = qe_create_question('multichoice', 'one_of_four', $mcform('Texto v1: la correcta es Alfa', 0));
    rec('V-01', $gid, 'Pregunta v1 creada en la categoria hija; version=1', '1/'.$cat->id, $q1->version.'/'.$DB->get_field('question_bank_entries', 'questioncategoryid', ['id' => $q1->questionbankentryid]));
    $quiz = qe_mkquiz($g, $course, 'QE quiz versionado');
    quiz_add_quiz_question($q1->id, $DB->get_record('quiz', ['id' => $quiz->id]), 0, 1);
    \mod_quiz\grade_calculator::create(\mod_quiz\quiz_settings::create($quiz->id))->recompute_quiz_sumgrades();
    $slot = $DB->get_record('quiz_slots', ['quizid' => $quiz->id, 'slot' => 1], '*', MUST_EXIST);
    $ref = $DB->get_record('question_references', ['component' => 'mod_quiz', 'questionarea' => 'slot', 'itemid' => $slot->id], '*', MUST_EXIST);
    rec('V-02', $gid, 'quiz_add_quiz_question guarda question_references.version = NULL ("Always latest") y apunta a la bank entry, no a la pregunta', 'null/'.$q1->questionbankentryid, fmt($ref->version).'/'.$ref->questionbankentryid);
    // --- intento 1 (en curso) sobre v1
    $a1 = qe_attempt($quiz, $user, 1, null, false);
    $ids1 = qe_attempt_qids($a1->get_attemptid());
    rec('V-03', $gid, 'Intento 1 referencia question.id de la v1', $q1->id, $ids1[0]);
    $qa1 = $a1->get_question_attempt(1); $order1 = $qa1->get_step(0)->get_qt_var('_order');
    // --- nueva version v2 (cambia texto y la correcta pasa a Beta)
    $q2 = qe_create_question('multichoice', 'one_of_four', $mcform('Texto v2: la correcta es Beta', 1), $q1);
    $vers = $DB->get_records('question_versions', ['questionbankentryid' => $q1->questionbankentryid], 'version', 'version, questionid, status');
    rec('V-04', $gid, 'Editar crea FILA question NUEVA y version 2 en la misma bank entry', '1,2 / ids distintos', implode(',', array_keys($vers)).' / '.(count(array_unique(array_column($vers, 'questionid'))) == 2 ? 'ids distintos' : 'mismo id'), 'q1='.$q1->id.' q2='.$q2->id);
    $a1b = \mod_quiz\quiz_attempt::create($a1->get_attemptid());
    rec('V-05', $gid, 'Intento 1 (en curso) sigue mostrando el texto v1 tras crear v2', 'Texto v1', substr(trim(strip_tags($a1b->get_question_attempt(1)->get_question()->questiontext)), 0, 8).'', 'id pregunta='.$a1b->get_question_attempt(1)->get_question()->id);
    rec('V-05b', $gid, 'question_attempts.questionid del intento 1 sigue = v1', $q1->id, qe_attempt_qids($a1->get_attemptid())[0]);
    rec('V-05c', $gid, '_order del intento 1 invariable tras la nueva version (ids = answers de la v1)', 'true', fmt(count(array_diff(explode(',', $order1), array_keys($DB->get_records('question_answers', ['question' => $q1->id], '', 'id')))) == 0 && $order1 === $a1b->get_question_attempt(1)->get_step(0)->get_qt_var('_order')), '_order='.$order1);
    // responde "Alfa" (correcta en v1) y termina => se califica contra v1
    $qa = $a1b->get_question_attempt(1); $q = $qa->get_question(); $alfaidx = array_search($DB->get_field('question_answers', 'id', ['question' => $q1->id, 'answer' => 'Alfa']), explode(',', $order1));
    $a1b->process_submitted_actions(time(), false, qe_post($a1b, 1, ['answer' => $alfaidx])); $a1b->process_submit(time(), false); $a1b->process_grade_submission(time());
    $a1c = \mod_quiz\quiz_attempt::create($a1->get_attemptid());
    rec('V-06', $gid, 'Responder "Alfa" (correcta en v1, incorrecta en v2) y terminar => se califica con la v1: mark=1', 1.0, (float)$a1c->get_question_attempt(1)->get_mark(), 'estado '.(string)$a1c->get_question_attempt(1)->get_state());
    // intento 2 => v2
    $a2 = qe_attempt($quiz, $user, 2, null, false); $ids2 = qe_attempt_qids($a2->get_attemptid());
    rec('V-07', $gid, 'Intento 2 usa la ultima version (v2) con "Always latest"', $q2->id, $ids2[0]);
    $a2->process_submit(time(), false); $a2->process_grade_submission(time());
    // version fija
    $struct = \mod_quiz\structure::create_for_quiz(\mod_quiz\quiz_settings::create($quiz->id));
    $struct->update_slot_version($slot->id, 1);
    $a3 = qe_attempt($quiz, $user, 3, null, false); $a3->process_submit(time(), false); $a3->process_grade_submission(time());
    rec('V-08', $gid, 'Tras fijar la version 1 en el slot, el intento 3 usa v1', $q1->id, qe_attempt_qids($a3->get_attemptid())[0]);
    $struct = \mod_quiz\structure::create_for_quiz(\mod_quiz\quiz_settings::create($quiz->id)); $struct->update_slot_version($slot->id, null);
    $refv = $DB->get_field('question_references', 'version', ['id' => $ref->id]);
    $a4 = qe_attempt($quiz, $user, 4, null, false); $a4->process_submit(time(), false); $a4->process_grade_submission(time());
    rec('V-09', $gid, 'update_slot_version(null) restablece "Always latest": intento 4 usa v2', $q2->id, qe_attempt_qids($a4->get_attemptid())[0], 'version en references='.fmt($refv));
    // borrador v3
    $q3 = qe_create_question('multichoice', 'one_of_four', $mcform('Texto v3 BORRADOR', 2) + ['status' => question_version_status::QUESTION_STATUS_DRAFT], $q2);
    $v3 = $DB->get_record('question_versions', ['questionid' => $q3->id]);
    $a5 = qe_attempt($quiz, $user, 5, null, false); $a5->process_submit(time(), false); $a5->process_grade_submission(time());
    rec('V-10', $gid, 'Version 3 en estado draft: el intento 5 sigue usando la ultima version LISTA (v2)', $q2->id, qe_attempt_qids($a5->get_attemptid())[0], 'v3 version='.$v3->version.' status='.$v3->status);
    // _order barajado persistido
    $rows = $DB->get_records_sql("SELECT d.name, d.value FROM {question_attempt_step_data} d JOIN {question_attempt_steps} s ON s.id = d.attemptstepid JOIN {question_attempts} qa ON qa.id = s.questionattemptid JOIN {quiz_attempts} quiza ON quiza.uniqueid = qa.questionusageid WHERE quiza.id = ? AND s.sequencenumber = 0", [$a2->get_attemptid()]);
    $names = array_map(fn($r) => $r->name, $rows);
    rec('V-11', $gid, 'Paso 0 de un intento con multichoice barajada guarda variable "_order" (ids de question_answers separados por coma)', 'true', fmt(in_array('_order', $names)), 'vars='.implode(',', $names));
    $ordersSeen = []; foreach ([$a1, $a2, $a3, $a4, $a5] as $a) { $ordersSeen[] = \mod_quiz\quiz_attempt::create($a->get_attemptid())->get_question_attempt(1)->get_step(0)->get_qt_var('_order'); }
    rec('V-12', $gid, 'Cada intento tiene su propio _order (5 intentos: al menos 2 ordenes distintos)', 'true', fmt(count(array_unique($ordersSeen)) >= 2), implode(' | ', $ordersSeen));
    $re = \mod_quiz\quiz_attempt::create($a2->get_attemptid()); $reorder = $re->get_question_attempt(1)->get_question()->get_order($re->get_question_attempt(1));
    rec('V-13', $gid, 'Recargar el intento 2 reproduce el mismo orden (get_order == _order guardado)', fmt($ordersSeen[1]), implode(',', $reorder));
    // [V-50..V-53 al final del bloque de aleatorias]
    // --- aleatorias
    $rcat = $qg->create_question_category(['contextid' => $bctx->id, 'parent' => $top->id, 'name' => 'qe aleatorias']);
    $subcat = $qg->create_question_category(['contextid' => $bctx->id, 'parent' => $rcat->id, 'name' => 'qe aleatorias sub']);
    $pool = []; foreach (['p1', 'p2', 'p3', 'p4'] as $nm) { $pool[$nm] = qe_create_question('truefalse', 'true', ['name' => 'QE rnd '.$nm, 'category' => $rcat->id]); }
    $draft = qe_create_question('truefalse', 'true', ['name' => 'QE rnd draft', 'category' => $rcat->id, 'status' => question_version_status::QUESTION_STATUS_DRAFT]);
    $subq = qe_create_question('truefalse', 'true', ['name' => 'QE rnd sub', 'category' => $subcat->id]);
    $rquiz = qe_mkquiz($g, $course, 'QE quiz aleatorio');
    $rstruct = \mod_quiz\structure::create_for_quiz(\mod_quiz\quiz_settings::create($rquiz->id));
    $fc = ['filter' => ['category' => ['jointype' => \core_question\local\bank\condition::JOINTYPE_DEFAULT, 'values' => [$rcat->id], 'filteroptions' => ['includesubcategories' => false]]]];
    $rstruct->add_random_questions(1, 1, $fc);
    \mod_quiz\grade_calculator::create(\mod_quiz\quiz_settings::create($rquiz->id))->recompute_quiz_sumgrades();
    $rslot = $DB->get_record('quiz_slots', ['quizid' => $rquiz->id, 'slot' => 1], '*', MUST_EXIST);
    $sref = $DB->get_record('question_set_references', ['component' => 'mod_quiz', 'questionarea' => 'slot', 'itemid' => $rslot->id], '*', MUST_EXIST);
    $fcd = json_decode($sref->filtercondition, true);
    rec('V-20', $gid, 'Slot aleatorio: fila en question_set_references (NO en question_references)', 'set_ref=1 ref=0', 'set_ref=1 ref='.$DB->count_records('question_references', ['component' => 'mod_quiz', 'questionarea' => 'slot', 'itemid' => $rslot->id]));
    rec('V-21', $gid, 'filtercondition JSON con filter.category.values=[cat] e includesubcategories=false', json_encode([$rcat->id]).'/false', json_encode($fcd['filter']['category']['values']).'/'.fmt($fcd['filter']['category']['filteroptions']['includesubcategories']), 'questionscontextid='.$sref->questionscontextid.' json='.substr($sref->filtercondition, 0, 150));
    $drawn = [];
    for ($i = 1; $i <= 4; $i++) { $ao = qe_attempt($rquiz, $user, $i, null, false); $drawn[] = qe_attempt_qids($ao->get_attemptid())[0]; $ao->process_submit(time(), false); $ao->process_grade_submission(time()); }
    $poolids = array_map(fn($q) => $q->id, $pool);
    rec('V-22', $gid, '4 intentos aleatorios: todas las preguntas salen de la categoria (ready, sin subcategoria, sin draft)', 'true', fmt(count(array_diff($drawn, $poolids)) == 0), 'sorteadas='.implode(',', $drawn).' pool='.implode(',', $poolids).' draft='.$draft->id.' sub='.$subq->id);
    rec('V-23', $gid, '4 intentos del mismo usuario con 4 candidatas: el sorteo evita repetir (4 distintas)', 4, count(array_unique($drawn)));
    $ao = qe_attempt($rquiz, $user, 5, null, false); $d5 = qe_attempt_qids($ao->get_attemptid())[0];
    rec('V-24', $gid, 'Quinto intento (pool agotado): sigue sorteando de la categoria', 'true', fmt(in_array($d5, $poolids)), 'q='.$d5);
    // includesubcategories=true
    $fc2 = $fc; $fc2['filter']['category']['filteroptions']['includesubcategories'] = true;
    $DB->set_field('question_set_references', 'filtercondition', json_encode($fc2), ['id' => $sref->id]);
    $seen = []; for ($i = 6; $i <= 17; $i++) { $ao = qe_attempt($rquiz, $user, $i, null, false); $seen[] = qe_attempt_qids($ao->get_attemptid())[0]; $ao->process_submit(time(), false); $ao->process_grade_submission(time()); }
    rec('V-25', $gid, 'includesubcategories=true: la pregunta de la subcategoria entra en el sorteo (12 intentos) y el draft nunca', 'sub=true draft=false', 'sub='.fmt(in_array($subq->id, $seen)).' draft='.fmt(in_array($draft->id, $seen)), 'sorteadas='.implode(',', $seen));

    $def2 = question_bank::load_question($q2->id); $qa1f = \mod_quiz\quiz_attempt::create($a1->get_attemptid())->get_question_attempt(1);
    $msg = $qa1f->validate_can_regrade_with_other_version($def2);
    rec('V-52', $gid, 'validate_can_regrade_with_other_version(v1 -> v2, mismo n de opciones) = null (permitido)', 'null', fmt($msg), '');
    $msg2 = $qa1f->validate_can_regrade_with_other_version(question_bank::load_question($pool['p1']->id));
    rec('V-53', $gid, 'validate_can_regrade_with_other_version(multichoice -> truefalse) devuelve mensaje de error', 'mensaje', $msg2 ? 'mensaje' : 'null', substr(strip_tags((string)$msg2), 0, 100));
    // --- opcion borrada tras el intento y regrade con otra version
    $a6 = qe_attempt($quiz, $user, 6, null, false); $o6 = explode(',', $a6->get_question_attempt(1)->get_step(0)->get_qt_var('_order'));
    $victim = $o6[1]; $DB->delete_records('question_answers', ['id' => $victim]); question_bank::notify_question_edited($q2->id);   // invalida la cache questiondata
    $a6r = \mod_quiz\quiz_attempt::create($a6->get_attemptid()); $qq = $a6r->get_question_attempt(1)->get_question(); $qq->get_order($a6r->get_question_attempt(1));
    $ans = $qq->answers[$victim] ?? null;
    rec('V-50', $gid, 'Se borra una opcion despues de iniciar el intento: el intento carga y fabrica una "opcion borrada" (id=0, fraccion 0, clase notifyproblem)', 'id=0 f=0 notifyproblem=true', $ans ? 'id='.$ans->id.' f='.fmt((float)$ans->fraction).' notifyproblem='.fmt(strpos($ans->answer, 'notifyproblem') !== false) : 'sin opcion', 'apply_attempt_state de multichoice');
    $a6r->process_submitted_actions(time(), false, qe_post($a6r, 1, ['answer' => 1])); $a6r->process_submit(time(), false); $a6r->process_grade_submission(time());
    $a6f = \mod_quiz\quiz_attempt::create($a6->get_attemptid());
    rec('V-51', $gid, 'Responder la opcion borrada y terminar => 0 (no se rompe el intento)', 'gradedwrong f=0', (string)$a6f->get_question_attempt(1)->get_state().' f='.fmt((float)$a6f->get_question_attempt(1)->get_fraction()));
    // --- persistencia por tipo: crear en BD, jugar, guardar quba, recargar
    $types = [['truefalse', 'true'], ['multichoice', 'one_of_four'], ['shortanswer', 'frogtoad'], ['numerical', 'pi'], ['essay', 'editor'], ['match', 'foursubq'], ['multianswer', 'twosubq'], ['ddwtos', 'fox'], ['ordering', 'moodle'], ['description', 'info'], ['calculatedsimple', 'sumwithvariants']];
    $dbq = [];
    foreach ($types as [$t, $w]) {
        try {
            $over = ['category' => $cat->id]; $dq = qe_create_question($t, $w, $over);
            $ql = question_bank::load_question($dq->id);
            $quba = question_engine::make_questions_usage_by_activity('core_question', context_system::instance()); $quba->set_preferred_behaviour('deferredfeedback');
            $s = $quba->add_question($ql, 1); $quba->start_all_questions();
            $cr = $quba->get_question($s)->get_correct_response();
            if ($t == 'essay') { $cr = ['answer' => 'texto del ensayo', 'answerformat' => FORMAT_HTML]; }
            if ($cr) { qpost($quba, $s, $cr); }
            $quba->finish_all_questions();
            $before = qobs($quba, $s); question_engine::save_questions_usage_by_activity($quba);
            $uid = $quba->get_id();
            $nsteps = $DB->count_records_sql("SELECT COUNT(1) FROM {question_attempt_steps} s JOIN {question_attempts} qa ON qa.id = s.questionattemptid WHERE qa.questionusageid = ?", [$uid]);
            $ndata = $DB->count_records_sql("SELECT COUNT(1) FROM {question_attempt_step_data} d JOIN {question_attempt_steps} s ON s.id = d.attemptstepid JOIN {question_attempts} qa ON qa.id = s.questionattemptid WHERE qa.questionusageid = ?", [$uid]);
            $names = $DB->get_fieldset_sql("SELECT DISTINCT d.name FROM {question_attempt_step_data} d JOIN {question_attempt_steps} s ON s.id = d.attemptstepid JOIN {question_attempts} qa ON qa.id = s.questionattemptid WHERE qa.questionusageid = ? ORDER BY d.name", [$uid]);
            $loaded = question_engine::load_questions_usage_by_activity($uid); $after = qobs($loaded, $s);
            rec('V-3'.$t, 'V/persistencia/'.$t, "Guardar y recargar el quba ($t): estado y mark idénticos", $before['state'].' f='.fmt($before['fraction']).' steps='.$before['steps'], $after['state'].' f='.fmt($after['fraction']).' steps='.$after['steps'], "filas: steps=$nsteps step_data=$ndata vars=".implode(',', array_map(fn($n) => strlen($n) > 24 ? substr($n, 0, 24).'..' : $n, $names)));
            $BENCH['rows'][$t] = ['steps' => $nsteps, 'data' => $ndata]; $dbq[$t] = $dq->id;
            question_engine::delete_questions_usage_by_activity($uid);
            if ($t == 'calculatedsimple') {
                $defs = $DB->count_records_sql("SELECT COUNT(1) FROM {question_datasets} qd WHERE qd.question = ?", [$dq->id]);
                $items = $DB->count_records_sql("SELECT COUNT(1) FROM {question_dataset_items} i JOIN {question_datasets} qd ON qd.datasetdefinition = i.definition WHERE qd.question = ?", [$dq->id]);
                rec('V-40', 'V/persistencia/calculatedsimple', 'Datasets en BD: 2 definiciones (a,b); el formulario trae 20 numeros intercalados => 10 items por definicion = 20 filas', '2/20/10', $defs.'/'.$items.'/'.$ql->get_num_variants(), 'definiciones/items/num_variants');
                $vars = []; $okv = true;
                for ($k = 0; $k < 12; $k++) { $quba2 = question_engine::make_questions_usage_by_activity('core_question', context_system::instance()); $quba2->set_preferred_behaviour('deferredfeedback'); $sl = $quba2->add_question(question_bank::load_question($dq->id), 1); $quba2->start_all_questions(); $qa2 = $quba2->get_question_attempt($sl); $vars[] = $qa2->get_variant(); $okv = $okv && $qa2->get_variant() >= 1 && $qa2->get_variant() <= 20 && $qa2->get_step(0)->get_qt_var('_var_a') !== null; }
                rec('V-41', 'V/persistencia/calculatedsimple', '12 intentos: variante aleatoria en 1..20 y _var_a/_var_b en el paso 0', 'true', fmt($okv), 'variantes='.implode(',', $vars));
            }
        } catch (\Throwable $e) { rec('V-3'.$t, 'V/persistencia/'.$t, "Round trip BD ($t)", 'ok', 'EXC '.get_class($e).': '.substr($e->getMessage(), 0, 120), '', false); }
    }

    // microbenchmark con BD: quba de 10 preguntas del mismo tipo (carga de definicion + start + respuesta + finish + INSERT + SELECT)
    function cpu_ms_() { $r = getrusage(); return ($r['ru_utime.tv_sec'] + $r['ru_stime.tv_sec']) * 1000 + ($r['ru_utime.tv_usec'] + $r['ru_stime.tv_usec']) / 1000; }
    foreach (['truefalse', 'multichoice', 'shortanswer', 'numerical', 'match', 'ordering'] as $t) {
        if (empty($dbq[$t])) { continue; }
        $w0 = microtime(true); $c0 = cpu_ms_(); $T = [];
        $quba = question_engine::make_questions_usage_by_activity('core_question', context_system::instance()); $quba->set_preferred_behaviour('deferredfeedback');
        for ($i = 0; $i < 10; $i++) { $quba->add_question(question_bank::load_question($dbq[$t]), 1); }
        $T['load_def'] = microtime(true) - $w0; $x = microtime(true);
        $quba->start_all_questions(); $T['start'] = microtime(true) - $x; $x = microtime(true);
        foreach ($quba->get_slots() as $sl) { $cr = $quba->get_question($sl)->get_correct_response(); if ($cr) { qpost($quba, $sl, $cr); } }
        $T['process'] = microtime(true) - $x; $x = microtime(true);
        $quba->finish_all_questions(); $T['finish'] = microtime(true) - $x; $x = microtime(true);
        question_engine::save_questions_usage_by_activity($quba); $T['save_db'] = microtime(true) - $x; $x = microtime(true);
        $l = question_engine::load_questions_usage_by_activity($quba->get_id()); $T['load_db'] = microtime(true) - $x;
        $BENCH['db'][$t] = array_map(fn($v) => round($v * 1000, 1), $T) + ['cpu_total_ms' => round(cpu_ms_() - $c0, 1), 'total_mark' => $l->get_total_mark()];
        question_engine::delete_questions_usage_by_activity($quba->get_id());
    }
} catch (\Throwable $e) { $RESULTS[] = ['V-ERR', 'V/setup', 'EXCEPCION en la parte V', '-', get_class($e).': '.substr($e->getMessage().' '.($e->debuginfo ?? ''), 0, 400), 'DIFF', basename($e->getFile()).':'.$e->getLine()]; if (getenv('QE_TRACE')) { fwrite(STDERR, $e->getTraceAsString()."\n"); } } }

// ================================================================= GRUPO P: MICROBENCHMARK (informativo)
function cpu_ms() { $r = getrusage(); return ($r['ru_utime.tv_sec'] + $r['ru_stime.tv_sec']) * 1000 + ($r['ru_utime.tv_usec'] + $r['ru_stime.tv_usec']) / 1000; }
if (!$filter || preg_match('/'.$filter.'/i', 'P- P/ benchmark')) {
    $bench = [['truefalse', fn() => mk('truefalse', 'true')], ['multichoice', f_mc_single([1, 0, 0, 0])], ['multichoice-multi', f_mc_multi([0.5, -1, 0.5, -1])], ['shortanswer', f_sa([['frog', 1.0], ['toad', 0.8], ['*', 0]])],
        ['numerical', f_num([['3.14', 1.0, 0.01], ['*', 0, 0]])], ['calculated', fn() => mk('calculated', 'sum')], ['calculatedsimple', fn() => mk('calculatedsimple', 'sum')], ['calculatedmulti', fn() => mk('calculatedmulti', 'singleresponse')],
        ['match', fn() => mk('match', 'foursubq')], ['gapselect', fn() => mk('gapselect', 'fox')], ['ddwtos', fn() => mk('ddwtos', 'fox')], ['ddimageortext', fn() => mk('ddimageortext', 'fox')], ['ddmarker', fn() => mk('ddmarker', 'fox')],
        ['ordering', fn() => mk('ordering', 'moodle')], ['multianswer', fn() => mk('multianswer', 'fourmc')], ['essay', fn() => mk('essay', 'editor')], ['description', fn() => mk('description', 'info')]];
    foreach (['deferredfeedback', 'interactive'] as $beh) {
        foreach ($bench as [$name, $fac]) {
            $q = $fac(); list($quba, $slot) = qstart($q, $beh, 1.0, 1); $quba->finish_all_questions();   // calentamiento (autoload)
            $N = 10; $t0 = microtime(true); $c0 = cpu_ms();
            for ($i = 0; $i < $N; $i++) {
                $q = $fac(); list($quba, $slot) = qstart($q, $beh, 1.0, 1);
                $cr = $quba->get_question($slot)->get_correct_response();
                if ($cr) { qpost($quba, $slot, $cr + ($beh == 'interactive' ? ['-submit' => 1] : [])); }
                $quba->finish_all_questions();
            }
            $BENCH['engine'][$beh][$name] = ['ms_wall_per_q' => round((microtime(true) - $t0) * 1000 / $N, 3), 'ms_cpu_per_q' => round((cpu_ms() - $c0) / $N, 3)];
        }
    }
}

// ---------------------------------------------------------------- SALIDA
$ok = 0; $n = 0; $diff = [];
foreach ($RESULTS as $r) { $n++; if ($r[5] === 'OK') { $ok++; } else { $diff[] = $r; } }
foreach ($RESULTS as $r) { echo implode(" | ", $r)."\n"; }
if (!empty($BENCH['engine'])) {
    echo "\n# MICROBENCHMARK (10 preguntas por tipo; start + save/submit respuesta correcta + finish; CPU PHP en memoria, sin BD)\n";
    echo "qtype | deferredfeedback ms/pregunta (cpu) | interactive ms/pregunta (cpu)\n";
    foreach ($BENCH['engine']['deferredfeedback'] as $k => $v) { echo $k.' | '.$v['ms_cpu_per_q'].' | '.$BENCH['engine']['interactive'][$k]['ms_cpu_per_q']."\n"; }
}
if (!empty($BENCH['db'])) {
    echo "\n# MICROBENCHMARK CON BD (quba de 10 preguntas del mismo tipo; tiempos totales en ms por quba de 10)\n";
    echo "qtype | load_def | start | process | finish | save_db | load_db | cpu_total\n";
    foreach ($BENCH['db'] as $k => $v) { echo $k.' | '.$v['load_def'].' | '.$v['start'].' | '.$v['process'].' | '.$v['finish'].' | '.$v['save_db'].' | '.$v['load_db'].' | '.$v['cpu_total_ms']."\n"; }
}
if (!empty($BENCH['rows'])) { echo "\n# FILAS por pregunta tras start+responder+finish (question_attempt_steps / question_attempt_step_data)\n"; foreach ($BENCH['rows'] as $k => $v) { echo $k.' | steps='.$v['steps'].' | step_data='.$v['data']."\n"; } }
echo "\nCHECKS=$n OK=$ok DIFF=".count($diff)."\n";
if (!empty($argv[3])) file_put_contents($argv[3], json_encode(['results' => $RESULTS, 'bench' => $BENCH], JSON_PRETTY_PRINT));
