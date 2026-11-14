import { describe, expect, it } from 'vitest';
import { typeOf } from '../src/mime';

/** El mismo vector que `ScormMimeTest.VECTOR` (backend): si cambia allí, cambia aquí. */
const VECTOR: Record<string, string> = {
  'index.html': 'text/html',
  'm1/pagina.htm': 'text/html',
  'js/app.js': 'text/javascript',
  'js/modulo.mjs': 'text/javascript',
  'css/estilo.css': 'text/css',
  'datos.json': 'application/json',
  'imsmanifest.xml': 'application/xml',
  'esquema.xsd': 'application/xml',
  'img/logo.svg': 'image/svg+xml',
  'img/a.png': 'image/png',
  'img/b.jpg': 'image/jpeg',
  'img/c.jpeg': 'image/jpeg',
  'img/d.gif': 'image/gif',
  'img/e.webp': 'image/webp',
  'img/f.avif': 'image/avif',
  'favicon.ico': 'image/x-icon',
  'video/clase.mp4': 'video/mp4',
  'video/clase.webm': 'video/webm',
  'video/clase.m4v': 'video/mp4',
  'video/clase.mov': 'video/quicktime',
  'video/clase.ogv': 'video/ogg',
  'audio/voz.mp3': 'audio/mpeg',
  'audio/voz.m4a': 'audio/mp4',
  'audio/voz.aac': 'audio/aac',
  'audio/voz.wav': 'audio/wav',
  'audio/voz.ogg': 'audio/ogg',
  'fuentes/a.woff': 'font/woff',
  'fuentes/a.woff2': 'font/woff2',
  'fuentes/a.ttf': 'font/ttf',
  'fuentes/a.otf': 'font/otf',
  'docs/guia.pdf': 'application/pdf',
  'leeme.txt': 'text/plain; charset=utf-8',
  'subtitulos/es.vtt': 'text/vtt',
  'viejo/anim.swf': 'application/x-shockwave-flash',
  'motor.wasm': 'application/wasm',
  // mayúsculas, sin extensión, desconocida, punto en la carpeta y archivo oculto
  'M1/INDEX.HTML': 'text/html',
  'Img/Foto.JPG': 'image/jpeg',
  'LICENSE': 'application/octet-stream',
  'datos.bin': 'application/octet-stream',
  'lib.v2/README': 'application/octet-stream',
  '.htaccess': 'application/octet-stream',
  'final.': 'application/octet-stream',
};

describe('mime', () => {
  it('vectorSharedWithTheBackend', () => {
    for (const [path, type] of Object.entries(VECTOR)) expect(typeOf(path), path).toBe(type);
  });
});
