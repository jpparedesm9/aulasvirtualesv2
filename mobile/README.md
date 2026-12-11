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
flutter run
```

## Opciones al compilar

| `--dart-define` | Por defecto | Para qué |
|---|---|---|
| `BASE_DOMAIN=...` | `aulasvirtuales.cloud` | Dominio que completa una dirección de una sola palabra |
| `ALLOW_HTTP=true` | `false` | Permite `http` contra una pila local. Solo tiene efecto en depuración |

## Estructura

```
lib/
  main.dart  app.dart  app_router.dart   composición: lo único que ve core Y features
  core/                                  lo compartido (config, tema, rutas, textos)
  features/<nombre>/                     una carpeta por funcionalidad
```

Los textos están en `lib/core/l10n/app_es.arb` (plantilla) y `app_en.arb`; `lib/core/l10n/gen` se genera a partir de ellos y no se edita a mano. Los colores salen de `context.colors`; solo `lib/core/theme` tiene colores literales.

## Reglas de importación

`test/architecture_test.dart` falla si se rompe alguna:

- `features/x` no importa nada de `features/y`.
- `core` no importa `features`, `app.dart` ni `app_router.dart`.
- Solo `core/network` importa `dio`.
- Solo `core/storage` importa `flutter_secure_storage`.
