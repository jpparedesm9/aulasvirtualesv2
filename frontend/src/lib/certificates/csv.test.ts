import { participantsCsv } from './csv';
import type { ParticipantRow } from './types';

const row = (over: Partial<ParticipantRow>): ParticipantRow => ({
  userId: 'u1', displayName: 'Ana', username: 'ana', groups: [], enrolmentStatus: 'ACTIVE', requiredDone: 1, requiredTotal: 2,
  attendance: { held: 0, attended: 0, percent: null }, grade: null, endorsed: false, endorsedBy: null, endorsedAt: null, participation: 'NOT_ENABLED', approval: 'NOT_ENABLED', ...over,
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
