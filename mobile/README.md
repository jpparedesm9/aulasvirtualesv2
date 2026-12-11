# App móvil de AulasVirtuales

Una sola app (iOS y Android) que cada persona conecta a su institución. Diseño: `docs/superpowers/specs/2026-12-11-app-movil-conexion-e-ingreso-diseno.md`.

Requiere Flutter 3.50.2 (Dart 3.14.2), la misma versión que usa la CI.

## Comandos

Desde `mobile/`:

```bash
flutter pub get          # instala los paquetes y genera los textos
flutter analyze
flutter test
dart format lib test     # la CI rechaza código sin formatear
```

## Opciones al compilar

| `--dart-define` | Por defecto | Para qué |
|---|---|---|
| `BASE_DOMAIN=...` | `aulasvirtuales.cloud` | Dominio que completa una dirección de una sola palabra |
| `ALLOW_HTTP=true` | `false` | Permite `http` hacia `localhost` y `*.localhost`. Solo tiene efecto en depuración |

Contra la pila local hacen falta las dos: `--dart-define=BASE_DOMAIN=localhost:3000 --dart-define=ALLOW_HTTP=true`. Con ellas, escribir `demo` en la app conecta con `http://demo.localhost:3000`. Para cualquier otro host la app exige `https`.

## Ejecutar contra una pila local desechable

Usa un proyecto de Compose aparte (`avmobile`), con sus propios volúmenes, para no aplicar migraciones a la base de desarrollo. Necesita Docker, Node 24 y los puertos 3000, 8080 y 55532 libres.

Desde la raíz del repositorio:

```bash
# 1. Base de datos y backend
POSTGRES_PORT=55532 docker compose -p avmobile -f infra/compose.dev.yml --profile full up -d --build --wait postgres backend

# 2. Frontend, en otra terminal. Si no existe frontend/.env, cópialo de frontend/.env.example
cd frontend
pnpm install
pnpm dev

# 3. Datos de ejemplo (de vuelta en la raíz, con el frontend ya arriba)
FRONTEND_URL=http://demo.localhost:3000 infra/dev/seed.sh http://localhost:8080
```

Los usuarios de ejemplo y sus contraseñas están en `infra/dev/seed.sh`.

El frontend va fuera de Docker porque hoy su imagen no compila: `frontend/src/lib/theme/contrast.test.ts` importa un archivo de `backend/`, que queda fuera del contexto de construcción.

Para borrar todo al terminar:

```bash
docker compose -p avmobile -f infra/compose.dev.yml --profile full down -v
```

La pila no trae un almacén de archivos: sin un almacén S3 configurado no se puede subir un logo y la app muestra las iniciales de la institución.

### Simulador de iOS

El Mac resuelve `demo.localhost` sin tocar nada. Desde `mobile/`, con un simulador arrancado:

```bash
flutter build ios --simulator --debug --dart-define=BASE_DOMAIN=localhost:3000 --dart-define=ALLOW_HTTP=true
xcrun simctl install booted build/ios/iphonesimulator/Runner.app
xcrun simctl launch booted cloud.aulasvirtuales.app
```

`flutter run` con las mismas dos opciones hace lo mismo y además recarga en caliente.

### Emulador de Android

```bash
flutter build apk --debug --dart-define=BASE_DOMAIN=localhost:3000 --dart-define=ALLOW_HTTP=true
adb reverse tcp:3000 tcp:3000    # la app
adb reverse tcp:8080 tcp:8080    # los archivos públicos (logo) que sirve el backend
adb install -r build/app/outputs/flutter-apk/app-debug.apk
```

**Android no resuelve `demo.localhost`** y la app responde «Sin conexión». Hay que darle al emulador un servidor DNS que conteste `127.0.0.1` a cualquier `*.localhost` (un DNS temporal en `127.0.0.1:53` del Mac) y arrancarlo con `emulator -avd <nombre> -dns-server 127.0.0.1`. Si arranca en modo avión: `adb shell cmd connectivity airplane-mode disable`. No se relajan las reglas de dirección de la app para esto.

### Google y Microsoft en local

Sin cuentas reales se puede usar el proveedor falso de las pruebas web (`frontend/e2e/support/fake-oidc.ts`, escucha en `127.0.0.1:18092`). El backend necesita `SSO_GOOGLE_ISSUER`, `SSO_MICROSOFT_AUTHORITY`, `SSO_CALLBACK_BASE_URL=http://localhost:3000`, `SSO_RETURN_SCHEME=http`, `SSO_RETURN_PORT=3000`, `SETTINGS_MASTER_KEY` y un administrador de plataforma (`PLATFORM_ADMIN_EMAIL`, `PLATFORM_ADMIN_PASSWORD`); después se guardan las aplicaciones en el portal de plataforma y se activan en la institución. Como el backend corre en un contenedor, además tiene que poder llegar a ese `127.0.0.1:18092` del Mac (con un reenvío de puerto dentro de su red).

## Estructura

```
lib/
  main.dart  app.dart  app_router.dart   composición: lo único que ve core Y features
  core/                                  lo compartido
    config/     opciones de compilación
    errors/     fallos y sus mensajes
    l10n/       textos
    network/    cliente HTTP y logos
    router/     rutas y a qué pantalla se puede entrar
    session/    instituciones guardadas, tokens y renovación
    storage/    preferencias y almacén seguro
    theme/      colores y tema
    widgets/    piezas de interfaz compartidas
  features/
    auth/          ingreso con contraseña, Google y Microsoft
    home/          inicio
    institutions/  conectar (dirección o QR) y lista
    settings/      idioma y apariencia
test/               refleja lib/; los dobles están en test/support/
```

Dentro de una funcionalidad: `presentation/` (pantallas), `domain/` (reglas sin red) y `data/` (llamadas), solo las que necesite.

Los textos están en `lib/core/l10n/app_es.arb` (plantilla) y `app_en.arb`; `lib/core/l10n/gen` se genera a partir de ellos y no se edita a mano. Los colores salen de `context.colors`; solo `lib/core/theme` tiene colores literales.

## Reglas de importación

`test/architecture_test.dart` falla si se rompe alguna:

- `features/x` no importa nada de `features/y`.
- `core` no importa `features`, `app.dart` ni `app_router.dart`.
- Solo `core/network` importa `dio`.
- Solo `core/storage` importa `flutter_secure_storage`.

## Cómo añadir una funcionalidad

1. Crea `lib/features/<nombre>/presentation/` con la pantalla (y `domain/` o `data/` si hacen falta).
2. Añade su camino en `lib/core/router/routes.dart` y su `GoRoute` en `lib/app_router.dart`. Si solo se puede ver con sesión, añade el caso en `lib/core/router/guard.dart`: las pantallas no deciden eso.
3. Para ir a la pantalla de otra funcionalidad usa `Routes`, sin importarla. Lo que usen dos funcionalidades sube a `core/`.
4. Para pedir datos con sesión usa `authorizedClientProvider`: renueva el token y repite la petición una vez. Las rutas cuelgan de `/bff/app/`, que solo deja pasar `public/`, `auth/` y `tenant/`.
5. Pon los textos en los dos `.arb` y ejecuta `flutter pub get`.
6. Escribe las pruebas en `test/features/<nombre>/`. `test/support/harness.dart` tiene `pumpApp` (la app entera) y `makeContainer`; `fake_server.dart` hace de servidor.
7. Los comentarios van en inglés, con formato Natural Docs (`docs/convencion-comentarios-natural-docs.md`).
