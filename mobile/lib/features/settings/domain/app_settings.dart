/// File: app_settings.dart
///
/// What the person chose for the whole app, whatever institution is active:
/// language and appearance. It is not secret, so it lives in the preferences.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart' show Locale, ThemeMode;

import '../../../core/storage/prefs.dart';

/// Preference holding the language code; absent to follow the system.
const _localeKey = 'settings.locale';

/// Preference holding the name of the `ThemeMode`; absent to follow the system.
const _themeKey = 'settings.theme';

/// Class: AppSettings
///
/// The choices of the person.
class AppSettings {
  const AppSettings({this.locale, this.themeMode = ThemeMode.system});

  /// Variable: locale
  ///
  /// Language of the app, or null to follow the phone.
  final Locale? locale;

  /// Variable: themeMode
  ///
  /// Light, dark, or whatever the phone says.
  final ThemeMode themeMode;
}

/// Class: SettingsController
///
/// Changes the settings. A change is visible at once, before it is written.
class SettingsController extends Notifier<AppSettings> {
  /// Function: build
  ///
  /// Reads what is saved. A value the app does not know counts as not chosen.
  @override
  AppSettings build() {
    final prefs = ref.watch(prefsProvider);
    return AppSettings(
      locale: switch (prefs.getString(_localeKey)) {
        'es' => const Locale('es'),
        'en' => const Locale('en'),
        _ => null,
      },
      themeMode:
          ThemeMode.values.asNameMap()[prefs.getString(_themeKey)] ??
          ThemeMode.system,
    );
  }

  /// Function: setLocale
  ///
  /// Chooses the language; null follows the phone.
  Future<void> setLocale(Locale? l) {
    state = AppSettings(locale: l, themeMode: state.themeMode);
    return _save(_localeKey, l?.languageCode);
  }

  /// Function: setThemeMode
  ///
  /// Chooses the appearance.
  Future<void> setThemeMode(ThemeMode m) {
    state = AppSettings(locale: state.locale, themeMode: m);
    return _save(_themeKey, m == ThemeMode.system ? null : m.name);
  }

  Future<void> _save(String key, String? value) {
    final prefs = ref.read(prefsProvider);
    return value == null ? prefs.remove(key) : prefs.setString(key, value);
  }
}

/// Variable: settingsProvider
///
/// The settings of the app.
final settingsProvider = NotifierProvider<SettingsController, AppSettings>(
  SettingsController.new,
);
