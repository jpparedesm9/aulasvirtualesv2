import { downloadTemplate, templateCsv } from './template';

describe('plantilla de la carga de usuarios', () => {
  it('en español: BOM, «;» y las cabeceras en español con una fila de ejemplo', () => {
    const csv = templateCsv('es');
    expect(csv.startsWith('﻿')).toBe(true);
    const [header, example, ...rest] = csv.slice(1).split('\r\n');
    expect(header).toBe('correo;nombre;usuario;rol;cohorte;curso;rol_curso;paralelo;idioma;cedula');
    expect(example!.split(';')).toHaveLength(10);
    expect(example).toMatch(/@/);
    expect(rest.filter(Boolean)).toHaveLength(0);
  });

  it('la plantilla incluye la columna cedula (es) / document (en)', () => {
    expect(templateCsv('es').split('\r\n')[0]!.split(';').at(-1)).toBe('cedula');
    expect(templateCsv('en').split('\r\n')[0]!.split(';').at(-1)).toBe('document');
  });

  it('en inglés: las cabeceras en inglés', () => {
    const csv = templateCsv('en');
    expect(csv.startsWith('﻿')).toBe(true);
    expect(csv.slice(1).split('\r\n')[0]).toBe('email;name;username;role;cohort;course;course_role;group;locale;document');
  });

  it('un idioma sin plantilla propia usa la española', () => {
    expect(templateCsv('pt')).toBe(templateCsv('es'));
  });

  describe('downloadTemplate', () => {
    const saved = URL.createObjectURL;
    const savedRevoke = URL.revokeObjectURL;
    afterEach(() => { URL.createObjectURL = saved; URL.revokeObjectURL = savedRevoke; vi.restoreAllMocks(); });

    it('descarga el CSV como archivo, sin pedir nada al servidor', async () => {
      const blobs: Blob[] = [];
      URL.createObjectURL = vi.fn((b: Blob) => { blobs.push(b); return 'blob:plantilla'; });
      URL.revokeObjectURL = vi.fn();
      const names: string[] = [];
      vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) { names.push(this.download); });
      const fetch = vi.spyOn(globalThis, 'fetch');
      downloadTemplate('en');
      expect(names).toEqual(['users-template.csv']);
      expect(blobs[0]!.type).toMatch(/^text\/csv/);
      // el BOM viaja en los bytes (lo pide Excel para leer UTF-8)
      const bytes = new Uint8Array(await blobs[0]!.arrayBuffer());
      expect([...bytes.slice(0, 3)]).toEqual([0xef, 0xbb, 0xbf]);
      expect(fetch).not.toHaveBeenCalled();
    });

    it('en español se llama plantilla-usuarios.csv', () => {
      URL.createObjectURL = vi.fn(() => 'blob:plantilla');
      URL.revokeObjectURL = vi.fn();
      const names: string[] = [];
      vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) { names.push(this.download); });
      downloadTemplate('es');
      expect(names).toEqual(['plantilla-usuarios.csv']);
    });
  });
});
