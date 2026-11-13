---
tipo: adr
estado: aceptada
fecha: 2026-11-12
tags: [decision, frente-d, sso, oidc, google, microsoft, inicio-de-sesion]
---

# ADR-0114: Inicio de sesión con Google y Microsoft, híbrido y abierto por defecto

## Contexto
El frente D de [[0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero]] pide poder afirmar «inicio de sesión único con Google o Microsoft». Hay instituciones cerradas, como colegios con Google Workspace o Microsoft 365 en su propio dominio, e instituciones abiertas al estilo Skool, que aceptan inscripciones de cualquier persona. La entrada ya estaba pensada para varios métodos (`AuthMethod`, tabla `tenant_auth_method` sin usar desde V2). Spec: `docs/superpowers/specs/2026-11-12-frente-d-inicio-de-sesion-google-microsoft-diseno.md`, aprobada el 2026-11-12 tras la revisión de un constructor independiente.

## Decisión
- **Solo Google y Microsoft**, en la versión de Microsoft para organizaciones y cuentas personales.
- **Ingreso siempre híbrido:** usuario y contraseña siguen en todas las instituciones. No hay modo «solo Google/Microsoft».
- **Aplicaciones de la plataforma** con **una dirección de regreso central** en el dominio principal (`/sso/callback/{proveedor}`). El backend habla directamente con Google y Microsoft: OIDC, código con PKCE, validación del ID token con `nimbus-jose-jwt`. Vuelve a la institución con un **pase de un solo uso** atado al navegador (cookie `av_sso`) y a la institución.
- **Abierto por defecto:** por proveedor, la institución elige quién puede crear cuenta al primer ingreso: *cualquiera* (por defecto), *solo sus dominios* (con cuentas administradas por la organización: `hd` de Google en la lista, Microsoft de organización) o *nadie nuevo*.
- **Reconocer a la persona:** primero por el vínculo `(institución, proveedor, identificador)`; si no, por correo verificado. Un vínculo por cuenta y proveedor. Solo cuentas `ACTIVE`. Cambiar el correo borra los vínculos.
- Las credenciales de las aplicaciones van cifradas en el portal de la plataforma; la configuración por institución, en `tenant_auth_method`.

## Alternativas descartadas
- Un intermediario de identidad (Keycloak, Nexus Identity): otro servicio que operar y un punto único de fallo para dos proveedores.
- Aplicaciones registradas por cada institución con regreso en su dominio: traslada el trámite técnico a cada colegio.
- Exigir dominios para activar un proveedor: impedía a las instituciones abiertas aceptar a cualquiera.

## Consecuencias
- Riesgo aceptado en una institución abierta: alguien que creó una cuenta personal de Google con un correo de otro dominio entra en la cuenta registrada con ese correo. La pantalla recomienda cerrar a dominios a quien tenga correo propio.
- Tareas del dueño de la plataforma: registrar las dos aplicaciones, la verificación de marca de Google, la verificación de publicador de Microsoft y publicar las páginas de privacidad y términos.
- Un bloqueo de la aplicación por la organización no se distingue de una cancelación: hace falta una guía para el informático de la institución.
- **Una caída del proveedor no debe tocar el ingreso con contraseña** (revisión final, I1): el descubrimiento se descarga fuera de todo `synchronized` (una descarga por proveedor a la vez; los demás esperan como mucho `app.sso.timeout`), porque con hilos virtuales en JDK 21 un bloqueo dentro de un monitor fija el hilo portador y paraba todo el backend. Descubrimiento y JWKS siguen sirviendo lo último bueno hasta 24 h si la renovación falla.
- `av_sso` va sin `__Host-` (necesita `Path=/bff/sso`): un host hermano con scripts (los de un dominio propio, que son de la institución, o `s3.` con archivos subidos) podría sembrarla. Es la misma exposición que ya tienen `av_at`/`av_kind`; se acepta y queda en el [[backlog]].

Relacionadas: [[0110-carga-masiva-de-usuarios-trabajo-por-tandas-y-cola-de-bienvenidas]].
