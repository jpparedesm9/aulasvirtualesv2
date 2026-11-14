// @vitest-environment node
// El protocolo del aula es una copia de la contenedora (`scorm-worker/player/protocol.ts`): se comparan los dos archivos de disco, byte a byte.
/* eslint-disable no-restricted-imports */
import { readFileSync } from 'node:fs';

describe('protocol', () => {
  it('isACopyOfTheContainerProtocol', () => {
    const aula = readFileSync(new URL('./protocol.ts', import.meta.url), 'utf8');
    const player = readFileSync(new URL('../../../../scorm-worker/player/protocol.ts', import.meta.url), 'utf8');
    expect(aula).toBe(player);
  });
});
