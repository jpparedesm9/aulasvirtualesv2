/**
 * Invalida la caché de la portada pública (y del tema/tenant) del host actual. Se llama tras publicar y tras cambiar «mostrar a quien ya
 * ingresó»; nunca tras guardar el borrador. Un fallo no debe estropear la acción que lo origina: solo se avisa en consola.
 */
export async function revalidateSite(): Promise<void> {
  try {
    const res = await fetch('/bff/revalidate', { method: 'POST', credentials: 'same-origin' });
    if (!res.ok) console.warn(`[site] la revalidación de la portada respondió ${res.status}`);
  } catch (e) {
    console.warn('[site] no se pudo revalidar la portada', e);
  }
}
