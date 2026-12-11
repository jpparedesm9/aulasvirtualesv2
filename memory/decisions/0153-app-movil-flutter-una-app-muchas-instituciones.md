---
tipo: adr
estado: aceptada
fecha: 2026-12-11
tags: [decision, app-movil, flutter, sso, oauth, bff, tenancy, auth]
---

# ADR-0153: App móvil en Flutter, una sola app para todas las instituciones

## Contexto
El dueño quiere empezar la app móvil con el modelo de la app de Moodle: una sola app en las tiendas, cada persona conecta su institución (con su logo en el ingreso) y puede guardar varias. Dos cosas impedían usar el backend tal cual: la institución se resuelve por host y solo el BFF puede reenviar ese host (`X-Proxy-Token`), y el regreso de Google/Microsoft termina en una ruta web con cookie. Ver [[0014-resolucion-host-dominios]], [[0015-auth-jwt-stateless]], [[0018-frontend-bff-cloudflare]] y [[0114-inicio-de-sesion-con-google-y-microsoft-abierto-por-defecto]].

## Decisión
- **Una app, muchas instituciones.** Se conecta escribiendo la dirección o escaneando un QR; sin directorio ni búsqueda por nombre.
- **Ruta móvil** `/bff/app/[...path]` en el host de la institución, con `Authorization: Bearer` y sin cookies. La resolución por host no cambia.
- **Google y Microsoft** en la hoja del navegador del sistema, con regreso por el esquema `aulasvirtuales://`. El pase solo vale con el vínculo que guarda la app.
- **Flutter** por funcionalidades, con Riverpod, go_router y dio, en `mobile/`.
- **Aspecto neutro:** grises; el único color es el logo de la institución.

Diseño completo: `docs/superpowers/specs/2026-12-11-app-movil-conexion-e-ingreso-diseno.md`. Plan: `docs/superpowers/plans/2026-12-11-app-movil-conexion-e-ingreso.md`.

## Alternativas
- Cabecera de institución sobre el host de la API: abre una segunda vía en el filtro que aísla a las instituciones.
- Enlaces universales para el regreso: iOS exige declarar los dominios al compilar y los dominios propios quedarían fuera.
- *Webview* embebido: Google lo bloquea y la app podría leer la contraseña.
- Bloc con capas estrictas, o monorepo de paquetes desde el primer día: más ceremonia o más herramientas de las que hoy se necesitan.

## Consecuencias
- El despliegue de la app depende de que el frontend y el backend publiquen antes la ruta móvil y el regreso a la app.
- Límite aceptado por el dueño (2026-12-11): si la respuesta de un refresco de token se pierde, la persona vuelve a ingresar. Queda en [[backlog]].
- Riesgo aceptado: una dirección falsa puede imitar la API (como en Moodle); una comprobación central rompería las instalaciones propias.

## Riesgos que quedan
- **El esquema `aulasvirtuales://` no es exclusivo.** Quien inicie un ingreso con Google/Microsoft desde la app, envíe a la víctima la dirección del proveedor y además tenga en el teléfono de la víctima una app maliciosa que reclame ese esquema, recibe el pase y tiene el vínculo. Es el riesgo residual que describe la RFC 8252; lo cerrarían los App Links (Android) y Universal Links (iOS).
- **La lista de regresos permitidos de la web comprueba el esquema y la ruta, no el host,** porque los dominios propios de las instituciones solo los conoce el backend. Qué podría salir mal: si el backend respondiera con una dirección equivocada (por un error o porque alguien logra engañarlo), la web enviaría el pase al `/login` o al `/bff/sso/finish` de otro host.
