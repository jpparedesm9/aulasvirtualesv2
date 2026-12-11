/// File: settings_screen.dart
///
/// The settings of the app: language, appearance, and what it is.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';
import 'package:package_info_plus/package_info_plus.dart';

import '../../../core/l10n/gen/app_localizations.dart';
import '../domain/app_settings.dart';

/// The version of the installed app.
final _versionProvider = FutureProvider<String>(
  (_) async => (await PackageInfo.fromPlatform()).version,
);

/// Stands for following the phone among the language codes of the choices.
const _systemLanguage = 'system';

/// Class: SettingsScreen
///
/// The screen at `Routes.settings`. Each row says what is chosen and opens the
/// choices; the last one shows the version and opens the licenses.
class SettingsScreen extends ConsumerWidget {
  const SettingsScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = AppLocalizations.of(context);
    final settings = ref.watch(settingsProvider);
    // Null until known, and if the phone cannot tell.
    final version = ref.watch(_versionProvider).value;
    // Each language is named in itself, so that it can be found by someone who
    // cannot read the current one.
    final languages = {
      _systemLanguage: l10n.system,
      'es': l10n.languageSpanish,
      'en': l10n.languageEnglish,
    };
    final appearances = {
      ThemeMode.system: l10n.system,
      ThemeMode.light: l10n.light,
      ThemeMode.dark: l10n.dark,
    };
    final language = settings.locale?.languageCode ?? _systemLanguage;
    return Scaffold(
      appBar: AppBar(title: Text(l10n.settingsTitle)),
      body: SafeArea(
        // Scrolls with a large font.
        child: ListView(
          padding: const EdgeInsets.symmetric(vertical: 8),
          children: [
            ListTile(
              leading: const Icon(Icons.language),
              title: Text(l10n.language),
              subtitle: Text(languages[language]!),
              onTap: () async {
                final controller = ref.read(settingsProvider.notifier);
                final code = await _choose(
                  context,
                  title: l10n.language,
                  choices: languages,
                  current: language,
                );
                if (code == null) return;
                await controller.setLocale(
                  code == _systemLanguage ? null : Locale(code),
                );
              },
            ),
            ListTile(
              leading: const Icon(Icons.brightness_6_outlined),
              title: Text(l10n.appearance),
              subtitle: Text(appearances[settings.themeMode]!),
              onTap: () async {
                final controller = ref.read(settingsProvider.notifier);
                final mode = await _choose(
                  context,
                  title: l10n.appearance,
                  choices: appearances,
                  current: settings.themeMode,
                );
                if (mode != null) await controller.setThemeMode(mode);
              },
            ),
            ListTile(
              leading: const Icon(Icons.info_outline),
              title: Text(l10n.about),
              subtitle: version == null ? null : Text(l10n.version(version)),
              onTap: () => showLicensePage(
                context: context,
                applicationName: l10n.appName,
                applicationVersion: version,
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// Shows the choices of a setting, with the current one marked.
///
/// Returns the one picked, or null when the person closes without picking.
Future<T?> _choose<T extends Object>(
  BuildContext context, {
  required String title,
  required Map<T, String> choices,
  required T current,
}) => showDialog<T>(
  context: context,
  builder: (context) => SimpleDialog(
    title: Text(title),
    children: [
      for (final MapEntry(key: value, value: label) in choices.entries)
        ListTile(
          contentPadding: const EdgeInsets.symmetric(horizontal: 24),
          title: Text(label),
          selected: value == current,
          trailing: value == current ? const Icon(Icons.check) : null,
          onTap: () => Navigator.of(context).pop(value),
        ),
    ],
  ),
);
