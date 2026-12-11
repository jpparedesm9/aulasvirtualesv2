/// File: app.dart
///
/// The root widget: router, themes and texts.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';

import 'app_router.dart';
import 'core/l10n/gen/app_localizations.dart';
import 'core/theme/theme.dart';
import 'features/settings/domain/app_settings.dart';

/// Class: AulasApp
///
/// The application. Language and brightness follow the system unless the person
/// chose otherwise; a phone in a language the app does not speak gets Spanish.
class AulasApp extends ConsumerWidget {
  const AulasApp({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final settings = ref.watch(settingsProvider);
    return MaterialApp.router(
      onGenerateTitle: (context) => AppLocalizations.of(context).appName,
      theme: buildTheme(Brightness.light),
      darkTheme: buildTheme(Brightness.dark),
      themeMode: settings.themeMode,
      locale: settings.locale,
      localizationsDelegates: AppLocalizations.localizationsDelegates,
      supportedLocales: AppLocalizations.supportedLocales,
      routerConfig: ref.watch(routerProvider),
    );
  }
}
