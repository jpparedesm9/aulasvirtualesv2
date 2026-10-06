// Simula, sin red externa, el rol HERRAMIENTA de un lanzamiento LTI 1.3 contra Moodle (plataforma):
// login por formulario -> mod/lti/launch.php -> (initiate login) -> mod/lti/auth.php -> id_token -> verificación con certs.php
// -> token.php (client_credentials con client_assertion firmado RS256) -> NRPS / AGS.
// Uso: LTI_KEYDIR=... node lti_flow.js <cmid> [usuario] [clave]
const crypto=require('crypto'),fs=require('fs'),path=require('path');
const BASE=process.env.BASE||'http://localhost:8080', TOOL='http://localhost:9091';
const keydir=process.env.LTI_KEYDIR||path.join(__dirname,'.keys'); const priv=fs.readFileSync(keydir+'/tool_private.pem');
const b64u=b=>Buffer.from(b).toString('base64url');
const sign=(claims,kid='tool-key-1')=>{const h=b64u(JSON.stringify({alg:'RS256',typ:'JWT',kid})),p=b64u(JSON.stringify(claims));const s=crypto.sign('RSA-SHA256',Buffer.from(h+'.'+p),priv);return h+'.'+p+'.'+b64u(s);};
const dec=t=>t.split('.').slice(0,2).map(x=>JSON.parse(Buffer.from(x,'base64url')));
const jar={}; const ck=()=>Object.entries(jar).map(([k,v])=>k+'='+v).join('; ');
async function req(url,opt={}){const t=process.hrtime.bigint();opt.headers={...(opt.headers||{}),cookie:ck()};opt.redirect='manual';
  const r=await fetch(url,opt);(r.headers.getSetCookie?.()||[]).forEach(c=>{const [kv]=c.split(';');const i=kv.indexOf('=');jar[kv.slice(0,i)]=kv.slice(i+1);});
  const body=await r.text();return {status:r.status,loc:r.headers.get('location'),body,ms:Number(process.hrtime.bigint()-t)/1e6};}
const form=(h)=>{const a=(h.match(/<form[^>]*action="([^"]*)"/)||[])[1];const f={};for(const m of h.matchAll(/<input[^>]*>/g)){const n=(m[0].match(/name="([^"]*)"/)||[])[1],v=(m[0].match(/value="([^"]*)"/)||[])[1];if(n)f[n]=(v||'').replace(/&amp;/g,'&').replace(/&quot;/g,'"');}return {action:(a||'').replace(/&amp;/g,'&'),fields:f};};
const sub=(u,suf)=>{const x=new URL(u);x.pathname+=suf;return x.toString();};
const log=(k,v)=>console.log('\n### '+k+'\n'+(typeof v==='string'?v:JSON.stringify(v,null,2)));
(async()=>{
  const cmid=process.argv[2],user=process.argv[3]||'ws_student1',pass=process.argv[4]||'Pass1234!x'; const timing={};
  let r=await req(BASE+'/login/index.php'); const lt=r.body.match(/name="logintoken" value="([^"]*)"/)[1];
  r=await req(BASE+'/login/index.php',{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:new URLSearchParams({username:user,password:pass,logintoken:lt})}); timing.login=r.ms;
  r=await req(BASE+'/mod/lti/launch.php?id='+cmid); timing['launch.php']=r.ms; const f1=form(r.body); log('1. launch.php devuelve formulario de initiate login',{status:r.status,action:f1.action,fields:f1.fields});
  // la herramienta recibe iss, login_hint, lti_message_hint, target_link_uri, client_id, lti_deployment_id y redirige a auth endpoint
  const state=crypto.randomBytes(8).toString('hex'),nonce=crypto.randomBytes(8).toString('hex');
  const q=new URLSearchParams({scope:'openid',response_type:'id_token',client_id:f1.fields.client_id,redirect_uri:TOOL+'/launch',login_hint:f1.fields.login_hint,lti_message_hint:f1.fields.lti_message_hint,state,response_mode:'form_post',nonce,prompt:'none'});
  r=await req(BASE+'/mod/lti/auth.php?'+q); timing['auth.php']=r.ms; const f2=form(r.body); log('2. auth.php devuelve formulario auto-submit hacia redirect_uri',{status:r.status,action:f2.action,fields:Object.keys(f2.fields),state_ok:f2.fields.state===state});
  const idt=f2.fields.id_token; const [h,p]=dec(idt);
  const jw=await (await fetch(BASE+'/mod/lti/certs.php')).json(); const k=jw.keys.find(x=>x.kid===h.kid); const pub=crypto.createPublicKey({key:k,format:'jwk'});
  const [a,b,s]=idt.split('.'); const ok=crypto.verify('RSA-SHA256',Buffer.from(a+'.'+b),pub,Buffer.from(s,'base64url'));
  log('3. id_token: cabecera, firma verificada contra certs.php, y claims',{header:h,signature_valid:ok,claims:p});
  // 4. token de servicio
  const tokurl=BASE+'/mod/lti/token.php'; const scopes=['https://purl.imsglobal.org/spec/lti-ags/scope/lineitem','https://purl.imsglobal.org/spec/lti-ags/scope/score','https://purl.imsglobal.org/spec/lti-ags/scope/result.readonly','https://purl.imsglobal.org/spec/lti-nrps/scope/contextmembership.readonly'].join(' ');
  const now=Math.floor(Date.now()/1000); const ca=sign({iss:f1.fields.client_id,sub:f1.fields.client_id,aud:tokurl,iat:now,exp:now+60,jti:crypto.randomUUID()});
  r=await req(tokurl,{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:new URLSearchParams({grant_type:'client_credentials',client_assertion_type:'urn:ietf:params:oauth:client-assertion-type:jwt-bearer',client_assertion:ca,scope:scopes})}); timing['token.php']=r.ms;
  log('4. token.php (client_credentials + private_key_jwt)',{status:r.status,body:r.body.slice(0,400)}); let at; try{at=JSON.parse(r.body).access_token}catch(e){}
  // negativo: assertion firmada con otra clave
  const bad=crypto.generateKeyPairSync('rsa',{modulusLength:2048}).privateKey; const bh=b64u(JSON.stringify({alg:'RS256',typ:'JWT'})),bp=b64u(JSON.stringify({iss:f1.fields.client_id,sub:f1.fields.client_id,aud:tokurl,iat:now,exp:now+60,jti:'x'}));
  const badca=bh+'.'+bp+'.'+b64u(crypto.sign('RSA-SHA256',Buffer.from(bh+'.'+bp),bad));
  r=await req(tokurl,{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:new URLSearchParams({grant_type:'client_credentials',client_assertion_type:'urn:ietf:params:oauth:client-assertion-type:jwt-bearer',client_assertion:badca,scope:scopes})});
  log('4b. token.php con assertion firmada por clave NO registrada',{status:r.status,body:r.body.slice(0,300)});
  const claims=p; const nrps=claims['https://purl.imsglobal.org/spec/lti-nrps/claim/namesroleservice'], ags=claims['https://purl.imsglobal.org/spec/lti-ags/claim/endpoint'];
  if(at&&nrps){ r=await req(nrps.context_memberships_url,{headers:{authorization:'Bearer '+at,accept:'application/vnd.ims.lti-nrps.v2.membershipcontainer+json'}}); timing.nrps=r.ms; log('5. NRPS memberships',{status:r.status,body:r.body.slice(0,700)}); }
  if(at&&ags){ r=await req(ags.lineitems,{headers:{authorization:'Bearer '+at,accept:'application/vnd.ims.lis.v2.lineitemcontainer+json'}}); timing.ags_lineitems=r.ms; log('6. AGS lineitems',{status:r.status,body:r.body.slice(0,700)});
    if(ags.lineitem){ const sc={userId:claims.sub,scoreGiven:80,scoreMaximum:100,activityProgress:'Completed',gradingProgress:'FullyGraded',timestamp:new Date().toISOString()};
      r=await req(sub(ags.lineitem,'/scores'),{method:'POST',headers:{authorization:'Bearer '+at,'content-type':'application/vnd.ims.lis.v1.score+json'},body:JSON.stringify(sc)}); timing.ags_score=r.ms; log('7. AGS POST score',{status:r.status,body:r.body.slice(0,300),sent:sc});
      r=await req(sub(ags.lineitem,'/results'),{headers:{authorization:'Bearer '+at,accept:'application/vnd.ims.lis.v2.resultcontainer+json'}}); log('8. AGS results',{status:r.status,body:r.body.slice(0,500)}); } }
  log('Latencias (ms)',timing);
})().catch(e=>{console.error(e);process.exit(1)});
