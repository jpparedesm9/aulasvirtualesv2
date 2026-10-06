const { chromium } = require('/opt/node-tools/node_modules/playwright');
const OUT='/home/user/aulasvirtualesv2/memory/attachments/moodle-ui', BASE='http://localhost:8080';
const shot=(p,n)=>p.screenshot({path:`${OUT}/${n}.jpg`,type:'jpeg',quality:55});
(async()=>{
 const b=await chromium.launch({args:['--no-sandbox']});
 const ctx=await b.newContext({viewport:{width:1366,height:850}}); const p=await ctx.newPage();
 const step=async(label,fn)=>{try{await fn();console.log('ok',label)}catch(e){console.log('FAIL',label,e.message.split('\n')[0].slice(0,100))}};
 await p.goto(BASE+'/login/index.php'); await p.fill('#username','student1'); await p.fill('#password','Pass1234!x');
 await Promise.all([p.waitForNavigation(),p.click('#loginbtn')]);
 await step('quiz view',async()=>{await p.goto(BASE+'/mod/quiz/view.php?id=6');await shot(p,'60-estudiante-quiz-inicio');});
 await step('start attempt',async()=>{await p.getByRole('button',{name:/attempt quiz/i}).click();await p.waitForSelector('.que',{timeout:30000});});
 await step('answer',async()=>{
   const q=p.locator('.que');
   await q.nth(0).locator('input[type=radio]').first().check();
   await q.nth(1).locator('.answer input[type=radio]').first().check();
   await shot(p,'61-estudiante-quiz-intento');});
 await step('finish',async()=>{
   await p.getByRole('link',{name:/finish attempt/i}).click(); await p.waitForLoadState();
   await shot(p,'62-estudiante-quiz-resumen');
   await p.getByRole('button',{name:/submit all and finish/i}).first().click();
   await p.waitForTimeout(800);
   await p.locator('.modal.show button:has-text("Submit all and finish"), .modal-footer .btn-primary').last().click();
   await p.waitForSelector('.que .state',{timeout:30000});
   await shot(p,'63-estudiante-quiz-revision');});
 await step('forum post',async()=>{
   await p.goto(BASE+'/mod/forum/post.php?forum=1');
   await p.fill('#id_subject','Hola desde el estudiante');
   await p.evaluate(()=>{const t=document.querySelector('#id_messageeditable'); if(t) t.innerHTML='<p>Mi primer mensaje</p>'; const ta=document.querySelector('#id_message'); if(ta) ta.value='<p>Mi primer mensaje</p>';});
   await shot(p,'64-estudiante-foro-nuevo');
   await p.getByRole('button',{name:/post to forum/i}).click(); await p.waitForLoadState();
   await shot(p,'65-estudiante-foro-resultado');});
 await step('assign view',async()=>{await p.goto(BASE+'/mod/assign/view.php?id=4');await shot(p,'66-estudiante-tarea');});
 await ctx.close();
 // teacher: quiz report + gradebook
 const c2=await b.newContext({viewport:{width:1366,height:850}}); const t=await c2.newPage();
 await t.goto(BASE+'/login/index.php'); await t.fill('#username','teacher1'); await t.fill('#password','Pass1234!x');
 await Promise.all([t.waitForNavigation(),t.click('#loginbtn')]);
 await step('quiz report',async()=>{await t.goto(BASE+'/mod/quiz/report.php?id=6&mode=overview');await shot(t,'70-docente-quiz-informe');});
 await step('quiz edit',async()=>{await t.goto(BASE+'/mod/quiz/edit.php?cmid=6');await shot(t,'71-docente-quiz-editar');});
 await step('grader',async()=>{await t.goto(BASE+'/grade/report/grader/index.php?id=2');await shot(t,'72-docente-calificador-con-nota');});
 await step('gradebook setup',async()=>{await t.goto(BASE+'/grade/edit/tree/index.php?id=2');await shot(t,'73-docente-config-calificaciones');});
 await b.close();
})();
