// Restaura el curso 2 al estado inicial tras las pruebas del editor: sangría 0 y orden 3,5 en la sección 0
const { chromium } = require('/opt/node-tools/node_modules/playwright');
(async()=>{const b=await chromium.launch({args:['--no-sandbox']});const p=await b.newPage({viewport:{width:1366,height:850}});p.setDefaultTimeout(15000);
for(let i=0;i<6;i++){await p.goto('http://localhost:8080/login/index.php');await p.fill('#username','teacher1');await p.fill('#password','Pass1234!x');await Promise.all([p.waitForNavigation(),p.click('#loginbtn')]);if(!/login\/index/.test(p.url()))break;await p.waitForTimeout(1500)}
await p.goto('http://localhost:8080/course/view.php?id=2');const sk=await p.evaluate(()=>M.cfg.sesskey);await p.goto('http://localhost:8080/course/view.php?id=2&edit=on&sesskey='+sk,{waitUntil:'networkidle'});
for(const id of ['3','5']){const li=p.locator(`li.activity[data-id="${id}"]`);await li.locator('a.dropdown-toggle[id^=action-menu-toggle]').first().click();await p.waitForTimeout(300);
 if(await li.locator('[data-action=cmMoveLeft]:visible').count()){await li.locator('[data-action=cmMoveLeft]:visible').click();await p.waitForTimeout(800)}else await p.keyboard.press('Escape');}
// mover Forum (5) tras Small files (3)
const li=p.locator('li.activity[data-id="5"]');await li.locator('a.dropdown-toggle[id^=action-menu-toggle]').first().click();await p.waitForTimeout(300);await li.locator('[data-action=moveCm]:visible').click();
await p.waitForSelector('.modal.show a[data-id]');await p.locator('.modal.show a.text-truncate[data-id="3"]').first().click();await p.waitForTimeout(1500);
console.log(await p.evaluate(()=>[...document.querySelectorAll('li.activity[data-id]')].map(e=>e.dataset.id)));
await p.goto('http://localhost:8080/course/view.php?id=2&edit=off&sesskey='+sk);await b.close()})()
