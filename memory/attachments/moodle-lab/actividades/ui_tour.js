// Flujos de UI (Playwright) sobre los cursos LIVE_act_*; capturas 8x-/9x- en memory/attachments/moodle-ui/
const { chromium } = require('/opt/node-tools/node_modules/playwright');
const OUT='/home/user/aulasvirtualesv2/memory/attachments/moodle-ui', BASE='http://localhost:8080';
const ID=JSON.parse(process.env.IDS);   // {disc, ...}
const shot=(p,n)=>p.screenshot({path:`${OUT}/${n}.jpg`,type:'jpeg',quality:55});
const step=async(l,fn)=>{try{await fn();console.log('ok',l)}catch(e){console.log('FAIL',l,e.message.split('\n')[0].slice(0,140))}};
async function login(b,u,pw='Pass1234!x'){const ctx=await b.newContext({viewport:{width:1366,height:850}});const p=await ctx.newPage();
 await p.goto(BASE+'/login/index.php');await p.fill('#username',u);await p.fill('#password',pw);await Promise.all([p.waitForNavigation(),p.click('#loginbtn')]);return [ctx,p];}
(async()=>{
 const b=await chromium.launch({args:['--no-sandbox']});
 // ---- estudiante s2: tarea en LIVE_act_comp
 let [c1,p]=await login(b,'act_s2');
 await step('assign estado',async()=>{await p.goto(BASE+`/mod/assign/view.php?id=${ID.assign}`);await shot(p,'80-estudiante-tarea-estado');});
 await step('assign editar',async()=>{await p.goto(BASE+`/mod/assign/view.php?id=${ID.assign}&action=editsubmission`);await p.waitForSelector('#id_onlinetext_editor_ifr, #id_onlinetext_editoreditable, textarea',{timeout:20000});await p.waitForTimeout(1500);
   await p.evaluate(()=>{const t=document.querySelector('#id_onlinetext_editoreditable'); if(t) t.innerHTML='<p>Respuesta escrita en el navegador</p>'; const ta=document.querySelector('#id_onlinetext_editor'); if(ta) ta.value='<p>Respuesta escrita en el navegador</p>'; if(window.tinyMCE&&tinyMCE.activeEditor) tinyMCE.activeEditor.setContent('<p>Respuesta escrita en el navegador</p>');});
   await shot(p,'81-estudiante-tarea-editar-envio'); await p.locator('#id_submitbutton').click(); await p.waitForLoadState(); await p.waitForTimeout(500);});
 await step('assign enviada',async()=>{await p.goto(BASE+`/mod/assign/view.php?id=${ID.assign}`);await shot(p,'82-estudiante-tarea-enviada');});
 await step('assign enviar',async()=>{const bt=p.getByRole('button',{name:/submit assignment/i});if(await bt.count()){await bt.click();await p.waitForLoadState();const cf=p.getByRole('button',{name:/continue/i});if(await cf.count()){await cf.first().click();await p.waitForLoadState();}} console.log('  submit flow done');});
 await c1.close();
 // ---- SCORM s2
 [c1,p]=await login(b,'act_s2'); const reqs=[]; p.on('request',r=>{if(/datamodel\.php/.test(r.url()))reqs.push(r.method()+' '+r.url().split('?')[0]+' '+(r.postData()||'').slice(0,200));});
 await step('scorm',async()=>{await p.goto(BASE+`/mod/scorm/view.php?id=${ID.scorm}`);await p.getByRole('button',{name:/enter/i}).first().click();await p.waitForLoadState();await p.waitForTimeout(3000);
   const f=p.frameLocator('#scorm_object'); await f.locator('#b85').click(); await p.waitForTimeout(2000); await shot(p,'88-estudiante-scorm-reproductor');});
 console.log('datamodel requests:',reqs.length); reqs.forEach(r=>console.log('  ',r));
 await c1.close();
 // ---- admin H5P
 [c1,p]=await login(b,'admin','Admin123!'); 
 await step('h5p',async()=>{await p.goto(BASE+`/mod/h5pactivity/view.php?id=${ID.h5p}`);await p.waitForTimeout(8000);await shot(p,'89-admin-h5p-contenido');});
 await c1.close();
 // ---- docente
 [c1,p]=await login(b,'act_teacher');
 await step('grader',async()=>{await p.goto(BASE+`/mod/assign/view.php?id=${ID.assign}&action=grader&userid=${ID.s2}`);await p.waitForTimeout(5000);await shot(p,'83-docente-tarea-calificador');});
 await step('forum qanda',async()=>{await p.goto(BASE+`/mod/forum/discuss.php?d=${ID.dq}`);await shot(p,'84-docente-foro-qanda-discusion');});
 await step('forum rating',async()=>{await p.goto(BASE+`/mod/forum/discuss.php?d=${ID.dg}`);await shot(p,'85-docente-foro-rating');});
 await step('workshop',async()=>{await p.goto(BASE+`/mod/workshop/view.php?id=${ID.ws}`);await shot(p,'87-docente-taller-cerrado');});
 await step('glossary',async()=>{await p.goto(BASE+`/mod/glossary/view.php?id=${ID.gl}&mode=approval`);await shot(p,'90-docente-glosario-pendiente');});
 await step('data',async()=>{await p.goto(BASE+`/mod/data/view.php?id=${ID.dt}`);await shot(p,'91-docente-bd-registros');});
 await step('choice',async()=>{await p.goto(BASE+`/mod/choice/view.php?id=${ID.ch}`);await shot(p,'92-docente-choice-resultados');});
 await step('feedback',async()=>{await p.goto(BASE+`/mod/feedback/analysis.php?id=${ID.fb}`);await shot(p,'93-docente-feedback-analisis');});
 await step('progress',async()=>{await p.goto(BASE+`/report/progress/index.php?course=${ID.compcourse}`);await shot(p,'95-docente-progreso-finalizacion');});
 await c1.close();
 [c1,p]=await login(b,'act_s3');
 await step('lesson',async()=>{await p.goto(BASE+`/mod/lesson/view.php?id=${ID.ls}`);await p.getByRole('link',{name:/./}).first().waitFor({timeout:5000}).catch(()=>{});await shot(p,'86-estudiante-leccion-rama');});
 await c1.close();
 [c1,p]=await login(b,'act_s1');
 await step('calendar',async()=>{await p.goto(BASE+`/calendar/view.php?view=upcoming&course=${ID.compcourse}`);await shot(p,'94-estudiante-calendario-eventos');});
 await c1.close(); await b.close();
})();
