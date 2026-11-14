import { readdirSync, readFileSync } from 'node:fs';
import { join, relative, sep } from 'node:path';
import { crc32 } from 'node:zlib';

/** Los archivos de una carpeta, recursivo, con su ruta relativa (con `/`) y en orden estable. */
function filesOf(dir: string, root = dir): { name: string; data: Buffer }[] {
  return readdirSync(dir, { withFileTypes: true })
    .sort((a, b) => a.name.localeCompare(b.name))
    .flatMap((e) => {
      const path = join(dir, e.name);
      if (e.isDirectory()) return filesOf(path, root);
      return e.isFile() ? [{ name: relative(root, path).split(sep).join('/'), data: readFileSync(path) }] : [];
    });
}

/**
 * Un `.zip` con el contenido de `dir` (sin la carpeta misma): entradas guardadas sin comprimir, nombres UTF-8 (bit 11) y el CRC-32 de
 * `zlib.crc32` (Node ≥ 22.2). Basta para los paquetes SCORM de la e2e, que son pequeños; no admite ZIP64.
 */
export function zipFolder(dir: string): Buffer {
  const locals: Buffer[] = [];
  const central: Buffer[] = [];
  let offset = 0;
  const files = filesOf(dir);
  for (const { name, data } of files) {
    const fileName = Buffer.from(name, 'utf8');
    const crc = crc32(data) >>> 0;
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);   // firma de la cabecera local
    local.writeUInt16LE(20, 4);           // versión necesaria
    local.writeUInt16LE(0x0800, 6);       // nombre en UTF-8
    local.writeUInt16LE(0, 8);            // sin compresión
    local.writeUInt16LE(0, 10);           // hora DOS
    local.writeUInt16LE(0x21, 12);        // fecha DOS (1980-01-01)
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(fileName.length, 26);
    local.writeUInt16LE(0, 28);
    locals.push(local, fileName, data);

    const entry = Buffer.alloc(46);
    entry.writeUInt32LE(0x02014b50, 0);   // firma del directorio central
    entry.writeUInt16LE(0x0314, 4);       // hecho por: Unix, 2.0
    entry.writeUInt16LE(20, 6);
    entry.writeUInt16LE(0x0800, 8);
    entry.writeUInt16LE(0, 10);
    entry.writeUInt16LE(0, 12);
    entry.writeUInt16LE(0x21, 14);
    entry.writeUInt32LE(crc, 16);
    entry.writeUInt32LE(data.length, 20);
    entry.writeUInt32LE(data.length, 24);
    entry.writeUInt16LE(fileName.length, 28);
    entry.writeUInt16LE(0, 30);           // extra
    entry.writeUInt16LE(0, 32);           // comentario
    entry.writeUInt16LE(0, 34);           // disco
    entry.writeUInt16LE(0, 36);           // atributos internos
    entry.writeUInt32LE((0o100644 << 16) >>> 0, 38);   // archivo normal (no enlace simbólico)
    entry.writeUInt32LE(offset, 42);
    central.push(entry, fileName);
    offset += local.length + fileName.length + data.length;
  }
  const centralSize = central.reduce((n, b) => n + b.length, 0);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0);       // fin del directorio central
  end.writeUInt16LE(0, 4);
  end.writeUInt16LE(0, 6);
  end.writeUInt16LE(files.length, 8);
  end.writeUInt16LE(files.length, 10);
  end.writeUInt32LE(centralSize, 12);
  end.writeUInt32LE(offset, 16);
  end.writeUInt16LE(0, 20);
  return Buffer.concat([...locals, ...central, end]);
}
