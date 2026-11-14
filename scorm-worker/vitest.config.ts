import { defineConfig } from 'vitest/config';

// test/: el Worker (entorno node, dobles en memoria); player/test/: la contenedora con scorm-again real (jsdom, por archivo).
export default defineConfig({
  test: { include: ['test/**/*.test.ts', 'player/test/**/*.test.ts'] },
});
