import { issuedCsv, participantsCsv } from './csv';
import type { IssuedItem, ParticipantRow } from './types';

const row = (over: Partial<ParticipantRow>): ParticipantRow => ({
  userId: 'u1', displayName: 'Ana', username: 'ana', groups: [], enrolmentStatus: 'ACTIVE', requiredDone: 1, requiredTotal: 2,
  attendance: { held: 0, attended: 0, percent: null }, grade: null, endorsed: false, endorsedBy: null, endorsedAt: null, participation: 'NOT_ENABLED', approval: 'NOT_ENABLED', participationCertificate: null, approvalCertificate: null, ...over,
});

describe('participantsCsv', () => {
  it('lleva BOM, «;», cabecera fija y vacíos para lo que no existe', () => {
    const text = participantsCsv([row({})], () => 'Activa');
    expect(text.startsWith('﻿nombre;usuario;paralelo;matricula;obligatorios;asistencia;nota;visto_bueno;participacion;aprobacion\r\n')).toBe(true);
    expect(text).toContain('\r\nAna;ana;;Activa;1/2;;;no;NOT_ENABLED;NOT_ENABLED\r\n');
  });
  it('entrecomilla «;» y comillas, y neutraliza fórmulas', () => {
    const text = participantsCsv([row({ displayName: 'Pérez; "Ana"', username: '@ana', groups: [{ id: 'g', name: 'A' }, { id: 'h', name: 'B' }] })], () => 'x');
    expect(text).toContain('\r\n"Pérez; ""Ana""";\'@ana;A | B;');
  });
});

describe('issuedCsv', () => {
  const item = (over: Partial<IssuedItem>): IssuedItem => ({
    id: 'c1', code: 'ABCD-EFGH-JKLM', type: 'PARTICIPATION', status: 'VALID', participantName: 'Ana', courseName: 'Matemática', issuedAt: '2026-03-01T10:00:00Z', issuedOn: '2026-03-01',
    manual: false, revokedAt: null, revokedOn: null, ...over,
  });
  const labels = { type: (t: IssuedItem['type']) => (t === 'APPROVAL' ? 'Aprobación' : 'Participación'), status: (s: IssuedItem['status']) => (s === 'VALID' ? 'Vigente' : 'Revocado'), yes: 'si', no: 'no' };

  it('lleva BOM, «;», cabecera fija y fechas ISO', () => {
    const text = issuedCsv([item({}), item({ code: 'ZZZZ', manual: true, status: 'REVOKED', revokedAt: '2026-03-02T00:00:00Z', revokedOn: '2026-03-02' })], labels);
    expect(text.startsWith('﻿codigo;participante;curso;tipo;emitido;manual;estado;revocado\r\n')).toBe(true);
    expect(text).toContain('\r\nABCD-EFGH-JKLM;Ana;Matemática;Participación;2026-03-01;no;Vigente;\r\n');
    expect(text).toContain('\r\nZZZZ;Ana;Matemática;Participación;2026-03-01;si;Revocado;2026-03-02\r\n');
  });
  it('entrecomilla «;» y neutraliza fórmulas en nombres y cursos', () => {
    const text = issuedCsv([item({ participantName: '=HYPERLINK("x")', courseName: 'Álgebra; 1' })], labels);
    expect(text).toContain(';"\'=HYPERLINK(""x"")";"Álgebra; 1";');
  });
});
