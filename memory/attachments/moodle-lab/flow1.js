const { chromium } = require('/opt/node-tools/node_modules/playwright');
const OUT='/home/user/aulasvirtualesv2/memory/attachments/moodle-ui', BASE='http://localhost:8080';
(async()=>{
 const b=await chromium.launch({args:['--no-sandbox']});
 const ctx=await b.newContext({viewport:{width:1366,height:850}}); const p=await ctx.newPage();
 await p.goto(BASE+'/login/index.php'); await p.fill('#username','teacher1'); await p.fill('#password','Pass1234!x');
 await Promise.all([p.waitForNavigation(),p.click('#loginbtn')]);
 // 1. activity chooser in edit mode
 await p.goto(BASE+'/course/view.php?id=2');
 await p.locator('input[name=setmode]').first().check({force:true}).catch(()=>{});
 await p.waitForTimeout(1500);
 await p.screenshot({path:OUT+'/50-docente-modo-edicion.jpg',type:'jpeg',quality:55});
 await p.locator('[data-action="open-chooser"]').first().click().catch(e=>console.log('chooser',e.message.slice(0,60)));
 await p.waitForTimeout(1500);
 await p.screenshot({path:OUT+'/51-docente-selector-actividades.jpg',type:'jpeg',quality:55});
 // 2. create quiz via form
 await p.goto(BASE+'/course/modedit.php?add=quiz&course=2&section=1&return=0');
 await p.fill('#id_name','Cuestionario Demo');
 await p.screenshot({path:OUT+'/52-docente-form-quiz.jpg',type:'jpeg',quality:55});
 await Promise.all([p.waitForNavigation({timeout:60000}),p.click('#id_submitbutton2')]);
 console.log('quiz created ->',p.url());
 // 3. assign: enable submission online text (edit existing)
 await b.close();
})();
