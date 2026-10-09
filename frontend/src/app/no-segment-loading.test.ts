/**
 * Un `loading.tsx` monta su esqueleto al instante y React retrasa ~300 ms (FALLBACK_THROTTLE_MS) mostrar el contenido real aunque
 * el backend responda en 100 ms. La carga se señala con NavigationFeedback (barra a los 400 ms, esqueleto a 1 s), no con segmentos.
 */
it('no route segment defines loading.tsx', () => {
  const found = Object.keys(import.meta.glob('/src/app/**/loading.{ts,tsx,js,jsx}', { eager: false }));
  expect(found).toEqual([]);
});
