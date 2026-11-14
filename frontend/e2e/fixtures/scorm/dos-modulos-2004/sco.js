/*
 * SCO de prueba de la e2e (SCORM 2004). Cada página fija antes `window.SCO = { scaled }` (puntaje del módulo al terminarlo).
 * - Busca `API_1484_11` subiendo por `window.parent` (como cualquier paquete) y llama a `Initialize`.
 * - Muestra la página guardada (`cmi.location`) y los datos de reanudación (`cmi.suspend_data`).
 * - «Avanzar»: pasa a la página siguiente, guarda ubicación y `suspend_data` y llama a `Commit`.
 * - «Anotar sin guardar»: añade una nota a `suspend_data` SIN `Commit` (solo llega si el cierre del módulo la envía).
 * - «Terminar módulo»: `completion_status=completed`, `score.scaled`, 30 s de sesión, `Commit` y `Terminate`.
 * - Al cerrar la página sin terminar (salir del reproductor, cambiar de módulo): `exit=suspend`, 30 s de sesión y `Terminate`, como
 *   hacen los paquetes reales en su `unload`.
 */
(function () {
  var cfg = window.SCO || {};

  function findApi(win) {
    for (var i = 0; win && i < 10; i += 1) {
      if (win.API_1484_11) return win.API_1484_11;
      if (win.parent === win) break;
      win = win.parent;
    }
    return null;
  }

  var api = findApi(window.parent === window ? null : window.parent);
  var status = document.getElementById('estado');
  var saved = document.getElementById('guardado');
  var finished = false;
  var page = 1;

  function render() {
    status.textContent = finished ? 'Módulo terminado' : 'Página ' + page;
    // Tras `Terminate` la API ya no responde: se deja lo último que se mostró.
    if (!finished) saved.textContent = 'Datos guardados: ' + (api.GetValue('cmi.suspend_data') || 'ninguno');
  }

  if (!api) {
    status.textContent = 'Sin API SCORM';
    return;
  }
  api.Initialize('');
  page = parseInt(api.GetValue('cmi.location'), 10) || 1;
  render();

  document.getElementById('avanzar').addEventListener('click', function () {
    page += 1;
    api.SetValue('cmi.location', String(page));
    api.SetValue('cmi.suspend_data', 'pagina=' + page);
    api.SetValue('cmi.completion_status', 'incomplete');
    api.Commit('');
    render();
  });

  document.getElementById('anotar').addEventListener('click', function () {
    api.SetValue('cmi.suspend_data', 'pagina=' + page + ';nota=sin-commit');
    render();
  });

  document.getElementById('terminar').addEventListener('click', function () {
    api.SetValue('cmi.completion_status', 'completed');
    api.SetValue('cmi.score.scaled', String(cfg.scaled));
    api.SetValue('cmi.exit', 'normal');
    api.SetValue('cmi.session_time', 'PT30S');
    api.Commit('');
    api.Terminate('');
    finished = true;
    render();
  });

  window.addEventListener('pagehide', function () {
    if (finished) return;
    finished = true;
    api.SetValue('cmi.exit', 'suspend');
    api.SetValue('cmi.session_time', 'PT30S');
    api.Terminate('');
  });
})();
