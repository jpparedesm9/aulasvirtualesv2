// Genera un par RSA-2048 (RS256) para la herramienta LTI de prueba. Salida: $LTI_KEYDIR (def. ./.keys): tool_private.pem, tool_public.pem, tool_jwk.json
const crypto=require('crypto'),fs=require('fs'),path=require('path');
const dir=process.env.LTI_KEYDIR||path.join(__dirname,'.keys'); fs.mkdirSync(dir,{recursive:true});
if(!fs.existsSync(dir+'/tool_private.pem')){
  const {publicKey,privateKey}=crypto.generateKeyPairSync('rsa',{modulusLength:2048});
  fs.writeFileSync(dir+'/tool_private.pem',privateKey.export({type:'pkcs8',format:'pem'}),{mode:0o600});
  fs.writeFileSync(dir+'/tool_public.pem',publicKey.export({type:'spki',format:'pem'}));
  const jwk=publicKey.export({format:'jwk'}); jwk.kid='tool-key-1'; jwk.alg='RS256'; jwk.use='sig';
  fs.writeFileSync(dir+'/tool_jwk.json',JSON.stringify({keys:[jwk]},null,2));
}
console.log(fs.readFileSync(dir+'/tool_public.pem','utf8'));
