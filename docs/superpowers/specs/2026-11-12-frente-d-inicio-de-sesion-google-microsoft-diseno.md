# Frente D: inicio de sesión con Google y Microsoft — diseño

Estado: **aprobada por el usuario el 2026-11-12** (tras la revisión del constructor y la decisión «abierto por defecto»). Decisión en [[0114-inicio-de-sesion-con-google-y-microsoft-abierto-por-defecto]]. Hoja de ruta: [ADR-0105](../../../memory/decisions/0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero.md), frente D.

## 1. Intención

La plataforma debe poder afirmar «inicio de sesión único con Google o Microsoft». Hay dos tipos de institución:
- **Abiertas, al estilo Skool:** academias o comunidades que aceptan inscripciones de cualquier persona; quieren que cualquiera entre y cree su cuenta con su Google o su Microsoft (también Gmail, Outlook, Hotmail).
- **Cerradas, como un colegio:** usan Google Workspace o Microsoft 365 con su propio dominio (`@colegio.edu.ec`) y quieren que solo entren cuentas de ese dominio.
Otras instituciones prefieren el método tradicional: para ellas no cambia nada.

Éxito: una persona de una institución que activó Google o Microsoft pulsa un botón en la pantalla de entrada, elige su cuenta institucional y queda dentro de su institución; la institución sigue decidiendo quién entra.

## 2. Decisiones del usuario (2026-11-12)

1. **Solo Google y Microsoft.** Ningún otro proveedor en este frente (ni Apple, ni SAML, ni un OIDC genérico).
2. **Ingreso híbrido siempre.** Usuario y contraseña siguen disponibles en todas las instituciones; Google y Microsoft son botones adicionales que cada institución activa. No existe un modo «solo Google/Microsoft».
3. **Quién entra** (revisado por el usuario el 2026-11-12: «por defecto debería estar abierto a menos que el administrador decida cerrar a un dominio en específico»):
   - Siempre entra quien ya tiene cuenta en la institución con el mismo correo que confirma el proveedor (cuenta creada a mano, por la carga masiva o por inscripción).
   - **Quién puede crear cuenta al primer ingreso**, por proveedor, a elección del administrador:
     - **Cualquiera** con cuenta de ese proveedor — **por defecto**;
     - **Solo correos de los dominios** que el administrador declara (y entonces también las cuentas existentes de esos dominios deben ser cuentas administradas por la organización, §6);
     - **Nadie nuevo**: solo entran las cuentas que ya existen.
   - La cuenta nueva queda sin cursos; respeta el tope de cupos del plan.
4. **Aplicaciones de la plataforma** (una de Google y una de Microsoft), registradas por el dueño de la plataforma, con **una dirección de regreso central** en el dominio principal. La institución no registra nada en Google ni en Microsoft: solo activa el proveedor y declara sus dominios.
5. **Camino 1:** el backend habla directamente con Google y Microsoft (OIDC, flujo de código con PKCE). Descartado un intermediario de identidad (Keycloak, Nexus Identity): otro servicio que operar y un punto único de fallo para dos proveedores. Descartadas las aplicaciones por institución: trasladan el trámite técnico a cada colegio.

### Enfoques considerados

| Enfoque | A favor | En contra | Elegido |
|---|---|---|---|
| **1. El backend habla con Google y Microsoft, regreso central y pase de vuelta** | Sin servicios nuevos; usa `AuthMethod`, `tenant_auth_method` y el portal cifrado que ya existen; los dominios propios funcionan sin registrarlos en los proveedores | Escribimos y mantenemos el intercambio OIDC | **Sí** (usuario, 2026-11-12) |
| 2. Intermediario de identidad (Keycloak, Nexus Identity) | Más proveedores (SAML, Apple) serían configuración | Otro servicio que operar y respaldar; si cae, nadie entra con proveedor; reglas por institución en dos sitios | No |
| 3. Aplicaciones de cada institución, regreso en su propio dominio | Cada colegio controla su aplicación | Trámite técnico para cada institución; contradice la decisión 4 | No |

## 3. Objetivos, no objetivos y anti-objetivos

**Objetivos**
- Botones «Entrar con Google» y «Entrar con Microsoft» en la pantalla de entrada de la institución, solo si la institución los activó y la plataforma tiene el proveedor configurado.
- Funciona en el subdominio (`colegio.aulasvirtuales.cloud`) y en el dominio propio verificado de la institución.
- Pantalla de administración de la institución para activar proveedores, declarar dominios y encender el alta automática.
- Campos del portal de la plataforma para guardar las credenciales de las dos aplicaciones, cifradas como las de R2.
- Páginas públicas de **política de privacidad** y **términos** en el dominio principal (las exigen Google y Microsoft para registrar las aplicaciones).

**No objetivos**
- Otros proveedores, SAML, OIDC genérico. (Las cuentas personales de Microsoft —Outlook, Hotmail, Live— **sí** entran: la aplicación de Microsoft admite organizaciones y cuentas personales.)
- Modo «solo Google/Microsoft» (decisión 2).
- Inicio de sesión único en la consola de la plataforma (`admin.`) o en el registro de instituciones del dominio principal.
- Sincronizar grupos, roles, matrículas o fotos desde Google o Microsoft; aprovisionamiento SCIM.
- Cerrar la sesión en Google o Microsoft al salir de Aulas Virtuales (solo se cierra la sesión local).
- Un registro de eventos de seguridad (no existe hoy; queda para otro momento).

**Anti-objetivos** (lo que haría fracasar el frente aunque funcione)
- Que entre alguien que la institución no quiere: en una institución **cerrada a dominios**, personas de otro dominio o cuentas personales creadas con un correo del dominio; en cualquier institución, personas de **otra** institución con su sesión.
- Tomar una cuenta ajena con un correo que el proveedor **no verificó**.
- Que una institución se quede sin poder entrar porque Google o Microsoft fallan: la contraseña sigue ahí (decisión 2).
- Que el pase de vuelta a la institución sirva dos veces, o en otro navegador, o en otra institución.

## 4. Cómo funciona para la persona

```
colegio.aulasvirtuales.cloud/login

[ G  Entrar con Google     ]
[ ⊞  Entrar con Microsoft  ]
──────────── o ────────────
Usuario o correo  [            ]
Contraseña        [            ]
[ Entrar ]   ¿Olvidaste tu contraseña?
```

1. Pulsa «Entrar con Google».
2. Va a Google, elige su cuenta (`prompt=select_account`) y acepta la primera vez.
3. Vuelve a su institución ya dentro, a la página de la que venía (`next`).
4. Si no puede entrar, vuelve a la pantalla de entrada de su institución con un aviso claro, por ejemplo:
   - «Tu cuenta maria@colegio.edu.ec no está registrada en Colegio X. Pide a tu institución que te dé de alta.»
   - «Tu cuenta está suspendida.»
   - «Colegio X no tiene cupos libres para cuentas nuevas.»
   - «Cancelaste el ingreso o tu organización aún no aprobó Aulas Virtuales. Si tu organización lo bloquea, pide a tu área de informática que lo apruebe.» (el proveedor devolvió `access_denied`). *Decisión del diseñador:* no se puede distinguir de forma fiable un bloqueo de la organización de una cancelación: Google muestra su propia página `admin_policy_enforced` y no vuelve, y Microsoft devuelve `access_denied` en ambos casos. El arreglo real es la guía para instituciones de §11.
   - «No pudimos completar el ingreso con Google. Inténtalo otra vez o entra con tu contraseña.» (error del proveedor, tiempo agotado)

## 5. Flujo técnico (camino 1)

Piezas: navegador, institución (`<host>` = subdominio o dominio propio verificado; Worker público con el BFF), dominio principal (`aulasvirtuales.cloud`, Worker público en modo plataforma), backend, proveedor.

1. **Inicio, en la institución.** El botón es un enlace (no un formulario: la CSP tiene `form-action 'self'`) a `https://<host>/bff/sso/start/{google|microsoft}?next=…`. El BFF llama al backend `POST /api/auth/sso/start {provider, next}` con el host reenviado como hoy (contexto de la institución). El backend:
   - comprueba que la plataforma tiene el proveedor configurado y la institución lo tiene activado;
   - crea un **flujo** con `state` (aleatorio), `nonce`, verificador PKCE, institución, proveedor, host de regreso (el host de la petición, que ya es un host verificado de esa institución), `next` saneado y caducidad de 10 minutos;
   - devuelve la URL de autorización del proveedor y un **vínculo del navegador** (aleatorio).
   El BFF guarda el vínculo en una cookie de la institución `av_sso` (HttpOnly, `SameSite=Lax`, ruta `/bff/sso`, 10 minutos) y responde 302 al proveedor.
2. **Proveedor.** Google: `https://accounts.google.com` (descubrimiento OIDC), permisos `openid email profile`. Microsoft: endpoint `https://login.microsoftonline.com/common/v2.0` (organizaciones y cuentas personales), permisos `openid email profile`. Ambos con `response_type=code`, `response_mode=query`, PKCE `S256`, `state`, `nonce`, `prompt=select_account`, y `redirect_uri=https://aulasvirtuales.cloud/sso/callback/{provider}`.
3. **Regreso central, en el dominio principal.** La ruta `/sso/callback/{provider}` del Worker público (superficie de plataforma) reenvía `code`, `state` o `error` al backend `POST /api/public/sso/callback` (contexto de plataforma, sin institución). El backend:
   - busca el flujo por `state` y lo **consume** (un solo uso; caducado o inexistente → error genérico);
   - si el proveedor devolvió `error` (p. ej. `access_denied`, `consent_required`), prepara el aviso correspondiente;
   - si no, canjea el `code` en el endpoint de tokens del proveedor (con el verificador PKCE y el secreto de la aplicación) y **valida el ID token**: firma con las claves publicadas del proveedor (JWKS, con caché), `iss`, `aud` = id de la aplicación, `exp`/`iat` con tolerancia de reloj corta, `nonce`;
   - obtiene el **correo verificado** (§6) y el identificador del proveedor (`sub`; en Microsoft, `tid` + `oid`);
   - con el contexto de la institución del flujo, **resuelve la cuenta** (§7);
   - crea un **pase** de un solo uso (aleatorio, guardado como hash, 60 segundos) atado a la institución, la cuenta y el vínculo del navegador del flujo;
   - devuelve al Worker la dirección de vuelta: `https://<host de regreso>/bff/sso/finish?pase=…` o, ante un error, `https://<host de regreso>/login?sso_error=<código>&next=…`.
   El Worker responde 302 a esa dirección. El dominio principal **no** fija ninguna cookie de sesión.
4. **Fin, en la institución.** `GET /bff/sso/finish?pase=…` lee la cookie `av_sso`, la borra y llama al backend `POST /api/auth/sso/exchange {pase, vínculo}` (contexto de la institución). El backend comprueba que el pase existe, no caducó, no se usó, es de esta institución y su vínculo coincide; lo consume, anota el ingreso (`last_login_at`) y emite los tokens de siempre (`TokenService.issueUserTokens`). El BFF fija las cookies de sesión de siempre (`av_at`, `av_rt`, `av_kind`) y redirige a `next` (con `safeNext`, solo rutas relativas).

Por qué así: el pase de vuelta solo funciona en el navegador que inició el ingreso (cookie `av_sso`), en la institución que lo inició y una sola vez; el dominio principal nunca tiene la sesión de nadie; los dominios propios funcionan sin registrarlos en Google ni en Microsoft.

## 6. Correo verificado y dominios

- **Google:** se usa `email` solo si `email_verified` es verdadero. Si el correo es de un dominio declarado, se exige además que el claim `hd` exista y **esté en la lista de dominios declarados** (cuenta administrada por Google Workspace, no una cuenta personal creada con ese correo). `hd` es el dominio **principal** de la organización de Workspace, no el del correo: quien tenga `@alumnos.colegio.edu.ec` en el Workspace de `colegio.edu.ec` llega con `hd=colegio.edu.ec`, así que la institución declara también su dominio principal (la ayuda de la pantalla lo dice). *Decisión del diseñador, tras la revisión.*
- **Microsoft, cuenta de organización** (`tid` distinto del de cuentas personales `9188040d-6c67-4c5b-b112-36a304b66dad`): el claim `email` puede no estar verificado. Se acepta como correo:
  - `email` solo si el claim opcional `xms_edov` («dueño del dominio verificado») es verdadero; si no,
  - `preferred_username` (el UPN), que Microsoft Entra solo permite en dominios verificados de la organización.
  La aplicación de Microsoft se registra pidiendo el claim opcional `xms_edov` (lo indica la guía de §11).
- **Microsoft, cuenta personal** (`tid` = `9188040d-6c67-4c5b-b112-36a304b66dad`): el correo es el de la cuenta (`email`, o `preferred_username` si falta), que Microsoft verificó al crearla. Una cuenta personal **nunca** cuenta como cuenta administrada de un dominio declarado.
- **Institución cerrada a dominios:** un correo de un dominio declarado solo se acepta de una cuenta **administrada por la organización**: Google con `hd` en la lista (ver arriba); Microsoft de organización (no personal). Un correo de otro dominio no entra por el proveedor en una institución cerrada, ni siquiera si la cuenta ya existe (sigue entrando con su contraseña). *Decisión del diseñador.*
- **Institución abierta (por defecto):** se acepta cualquier correo verificado por el proveedor, también de cuentas personales. Riesgo aceptado por el usuario: alguien que creó una cuenta personal de Google con un correo de otro dominio (por ejemplo, un exalumno con `maria@colegio.edu.ec` cuando ese correo ya no lo gestiona el colegio) entra a la cuenta de la institución registrada con ese correo. La ayuda de la pantalla recomienda cerrar a dominios a las instituciones con correo propio.
- **Comparación:** sin distinguir mayúsculas; el dominio es la parte tras la última `@`; un dominio declarado `colegio.edu.ec` no incluye subdominios (`alumnos.colegio.edu.ec` se declara aparte).
- **Dominios declarados:** lista por proveedor activado en la institución. Validación: nombres de dominio válidos, sin comodines, sin `gmail.com`, `googlemail.com`, `outlook.com`, `hotmail.com`, `live.com` ni otros dominios públicos de correo (lista fija en el código), hasta 20 por proveedor.

## 7. Resolver la cuenta

Con el correo verificado y el identificador del proveedor, dentro de la institución del flujo:

1. **Identidad ya vinculada:** si existe un vínculo `(institución, proveedor, identificador)`, la cuenta es esa, aunque el correo haya cambiado en el proveedor.
2. **Si no, por correo:** si hay una cuenta **activa** con ese correo **y esa cuenta no tiene todavía un vínculo con este proveedor**, se **vincula** la identidad y entra. Una cuenta con contraseña queda con ambas formas de entrar. Si la cuenta ya está vinculada a **otra** identidad de este proveedor (otra persona con el mismo correo: una cuenta borrada y recreada, un usuario de Microsoft reasignado), **no** se vincula ni entra: aviso «Esta cuenta ya está vinculada a otra cuenta de Google/Microsoft; pide a tu institución que revise el vínculo». *Decisión del diseñador, tras la revisión:* un vínculo por cuenta y proveedor (único también por (institución, cuenta, proveedor)).
3. **Si no hay cuenta:** según «Quién puede crear cuenta» del proveedor — **cualquiera** (por defecto), **solo dominios declarados** (y la cuenta del proveedor administrada por la organización, §6) o **nadie nuevo**. Si se permite:
   - se crea la cuenta activa, sin contraseña, con el nombre del proveedor (`name`, si falta, la parte local del correo) y un nombre de usuario generado como en la membresía (parte local saneada + sufijo aleatorio);
   - respeta el tope de cupos del plan (si no hay cupo: aviso «sin cupos»);
   - no recibe ningún rol más allá del implícito de usuario ni matrícula; no se envía el correo de bienvenida con enlace de contraseña.
   Si no se cumple: aviso «cuenta no registrada».
4. **Estado de la cuenta, antes de vincular:** solo una cuenta `ACTIVE` se vincula o entra. Suspendida → aviso de cuenta suspendida. Pendiente (alta de membresía esperando confirmación y pago) → no se vincula ni se activa: aviso «Completa primero tu inscripción desde el correo que te enviamos». *Decisión del diseñador:* activar una cuenta pendiente podría saltarse el pago de la membresía. El bloqueo por intentos de contraseña **no** se aplica a este camino y este camino no lo borra (hace falta un «anotar último ingreso» que no toque el bloqueo: `recordSuccessfulLogin` hoy lo limpia).
5. **Contraseña:** una cuenta creada por Google o Microsoft puede crearse una contraseña con «¿Olvidaste tu contraseña?», como las de la carga masiva (ingreso híbrido).

Los vínculos los ve el administrador en la ficha de la persona («Google vinculado el …») y puede quitarlos; la persona los ve en «Mi perfil» y también puede quitarlos. Quitar un vínculo no borra la cuenta: el siguiente ingreso con ese proveedor vuelve a vincular por correo (paso 2). **Cambiar el correo de una cuenta borra sus vínculos** (el servicio de cambio de correo de `identity` lo hace en la misma transacción), para que la persona anterior no conserve el acceso. *Decisión del diseñador, tras la revisión.*

## 8. Lo que configura cada quien

**Institución** — Administración → «Inicio de sesión» (`/admin/sign-in`, capacidad existente `tenant:settings:manage`):
- Por proveedor: activar y «Quién puede crear cuenta»: *Cualquiera con cuenta de Google/Microsoft* (por defecto) · *Solo correos de estos dominios* (con la lista de dominios; al menos uno) · *Nadie nuevo, solo cuentas existentes*. Cerrar a dominios también cierra el ingreso de cuentas existentes con correo de otro dominio (§6). Ayuda: «Si tu institución tiene correo propio en Google Workspace o Microsoft 365, cierra a tus dominios».
- Un proveedor que la plataforma no configuró aparece desactivado con la nota «La plataforma aún no ofrece este método».
- «Usuario y contraseña» aparece siempre activo y sin interruptor (decisión 2).
- Se guarda en `tenant_auth_method` (`method_code` = `google` | `microsoft`, `enabled`, `position`, `config` = `{signup: "ANYONE" | "DOMAINS" | "NONE", domains: [...]}`; `domains` solo cuenta con `DOMAINS`).

**Plataforma** — Consola → Ajustes → «Inicio de sesión» (`/console/settings/sso`):
- Google: id de cliente, secreto (cifrado).
- Microsoft: id de aplicación, secreto (cifrado), fecha de vencimiento del secreto. La consola avisa 30 días antes del vencimiento.
- «Probar»: comprueba que el descubrimiento OIDC del proveedor responde y que los campos están completos (no puede probar el secreto sin un ingreso real).
- Claves nuevas en `SettingKeys` y `SettingRegistry`: `auth.google.client_id`, `auth.google.client_secret` (secreto), `auth.microsoft.client_id`, `auth.microsoft.client_secret` (secreto), `auth.microsoft.secret_expires_at`.

**Endpoint público de métodos:** `GET /api/public/auth-methods` en el host de la institución devuelve los métodos activos para pintar la pantalla de entrada (siempre `local`, más `google` y `microsoft` si la plataforma los tiene y la institución los activó), en el orden de `position`.

## 9. Datos (migración nueva, `additive`)

- **`tenant_auth_method`**: ya existe (V2) y ya entra en el respaldo; solo se empieza a usar.
- **Vínculo de identidad** (tabla nueva, de la institución, RLS forzada, entra en el respaldo): institución, cuenta, proveedor, identificador del proveedor (Google `sub`; Microsoft `tid:oid`), correo al vincular, fecha de vínculo y de último uso. Único por (institución, proveedor, identificador). Se borra con la cuenta.
- **Flujos y pases** (temporales, no entran en el respaldo): el regreso central no tiene institución en contexto, así que el flujo se busca por `state` sin RLS de institución (como `tenant_domain`). El constructor decide si son una o dos tablas globales o un almacén en memoria compartido; se purgan solos al caducar. `state`, vínculo y pase se guardan como hash.

## 10. Seguridad y límites

- **Límites de frecuencia** (filtro existente, por IP y minuto): inicio 60, regreso central 60, canje 60. *Decisión del diseñador:* un aula de 35 personas detrás de una sola IP del colegio pulsa a la vez; el flujo ya es de un solo uso y atado al navegador, así que el límite solo frena abusos groseros. (El ingreso con contraseña tiene hoy 20 por IP y minuto y el mismo problema en aulas: queda anotado en el backlog, fuera de este frente.)
- **Rutas públicas nuevas** en `SecurityConfig` (`permitAll` y lista de rutas que ignoran `Authorization`): `/api/auth/sso/start`, `/api/auth/sso/exchange`, `/api/public/sso/callback`.
- **Sin dependencias nuevas de alto nivel:** se usa `nimbus-jose-jwt` (ya llega con el servidor de recursos; se declara explícita) para validar el ID token y armar las peticiones. No se usa `spring-security-oauth2-client` (su flujo con sesión de servidor no encaja con la sesión sin estado ni con el regreso central). *Decisión del diseñador.*
- **Tiempos:** llamadas al proveedor con tiempo máximo de 10 s; un fallo da el aviso genérico.
- **Pruebas sin Google ni Microsoft:** las URL de descubrimiento son propiedades (`app.sso.google.issuer`, `app.sso.microsoft.authority`) para apuntarlas a un proveedor simulado en las pruebas de integración y en la e2e (como el Bunny simulado).
- **Registro:** los fallos de validación del ID token y del pase se registran (sin tokens ni correos completos); un ingreso con proveedor actualiza `last_login_at`.

## 11. Lo que hace el dueño de la plataforma (fuera del código)

Se entrega una guía en `docs/deploy.md` (§ nueva) con los pasos ya explicados al usuario el 2026-11-12:
- Google Cloud: proyecto, «Google Auth Platform» (marca, público Externo y publicado, permisos básicos), cliente web con la dirección de regreso, verificación de marca.
- Microsoft Entra: registro para «cuentas en cualquier directorio organizativo y cuentas personales de Microsoft», dirección de regreso Web, secreto de 24 meses, claim opcional `xms_edov` en el token de ID, marca, **verificación de publicador** (programa de partners de Microsoft).
- Publicar las páginas de privacidad y términos (§12) antes de registrar.
- Guía corta para las instituciones: qué hacer si su organización bloquea aplicaciones externas (aprobar «Aulas Virtuales» en la consola de Google Workspace o en Microsoft Entra).

## 12. Páginas de privacidad y términos

En el dominio principal: `/privacidad` y `/terminos`, en español y en inglés, enlazadas desde el pie de la página principal y desde la pantalla de entrada. El constructor redacta un **borrador** en lenguaje claro con lo que la plataforma trata de verdad (cuentas, cursos, entregas, notas, certificados, correo, respaldos, proveedores: Cloudflare, Google y Microsoft para el ingreso, servicio de vídeo, correo). **El usuario revisa el texto antes de desplegar**: no es asesoría legal.

## 13. Accesibilidad, idioma y móvil

Botones con el texto y el logo de cada proveedor según sus guías de marca, con nombre accesible («Entrar con Google»); avisos de error en una región `role="alert"`; textos en español e inglés; pantalla de entrada y página de administración sin desbordamiento a 320 px; pruebas axe.

## 14. Pruebas que deben existir

- Validación del ID token: firma, `iss` (Microsoft por inquilino), `aud`, `exp`, `nonce`; correo de Google sin verificar rechazado; `hd` exigido y en la lista para correos de dominios declarados (incluido un correo de dominio secundario con `hd` = dominio principal); Microsoft con y sin `xms_edov`.
- Resolver cuenta: vínculo previo, por correo, cuenta ya vinculada a otra identidad (rechazo), alta con `ANYONE` (Gmail, cuenta personal de Microsoft), con `DOMAINS` (dominio declarado administrado; dominio declarado con cuenta personal → rechazo; otro dominio → rechazo también para cuenta existente), con `NONE`, sin cupo, suspendida, pendiente (sin vincular), cambio de correo que borra vínculos.
- Flujo de un solo uso: `state` repetido, pase repetido, pase de otra institución, pase sin la cookie `av_sso`, pase caducado.
- Dominio propio: inicio y fin en el dominio propio verificado.
- e2e con proveedor simulado: entrar con Google por correo existente, alta automática, cuenta no registrada, vuelta a `next`; pantalla de administración; 320 px.

## 15. Lo que queda al constructor

- Forma exacta del almacén de flujos y pases (§9), nombres de tablas y columnas, y la migración.
- Cómo se extiende `AuthMethod` (hoy solo lleva usuario y contraseña) o si el inicio de sesión con proveedor va por un servicio aparte que reutiliza `TokenService` (recomendado: aparte; `AuthMethodRegistry` sigue siendo de contraseña).
- Diseño visual de la página de administración y de los botones dentro de las guías de marca.
- Texto del borrador de privacidad y términos (§12).
