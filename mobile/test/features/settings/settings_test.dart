/// File: settings_test.dart
///
/// The settings of the app: language and appearance, what is remembered about
/// them, and the version and licenses.
library;

import 'package:app/core/router/routes.dart';
import 'package:app/core/storage/prefs.dart';
import 'package:app/features/settings/domain/app_settings.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:package_info_plus/package_info_plus.dart';

import '../../support/harness.dart';

/// Taps a row of the settings, which opens its choices.
Future<void> _open(WidgetTester t, String row) async {
  await t.tap(find.text(row));
  await t.pumpAndSettle();
}

/// Brightness the settings screen is painted with.
Brightness _brightness(WidgetTester t) =>
    Theme.of(t.element(find.byType(Scaffold).first)).brightness;

/// Sets the language of the phone while the app runs. `pumpApp` already takes
/// care of restoring it.
Future<void> _setPhoneLanguage(WidgetTester t, String code) async {
  t.platformDispatcher.localeTestValue = Locale(code);
  t.platformDispatcher.localesTestValue = [Locale(code)];
  await t.pumpAndSettle();
}

void main() {
  setUp(
    () => PackageInfo.setMockInitialValues(
      appName: 'AulasVirtuales',
      packageName: 'cloud.aulasvirtuales.app',
      version: '1.2.3',
      buildNumber: '4',
      buildSignature: '',
    ),
  );

  test('by default both follow the system', () {
    final s = makeContainer().read(settingsProvider);
    expect((s.locale, s.themeMode), (null, ThemeMode.system));
  });

  test('choices survive a restart', () async {
    final prefs = MemoryPrefs();
    final n = makeContainer(prefs: prefs).read(settingsProvider.notifier);
    await n.setLocale(const Locale('en'));
    await n.setThemeMode(ThemeMode.dark);
    final s = makeContainer(prefs: prefs).read(settingsProvider);
    expect((s.locale, s.themeMode), (const Locale('en'), ThemeMode.dark));
    expect(prefs.getString('settings.locale'), 'en');
    expect(prefs.getString('settings.theme'), 'dark');
  });

  test('going back to the system forgets the saved language', () async {
    final prefs = MemoryPrefs();
    final n = makeContainer(prefs: prefs).read(settingsProvider.notifier);
    await n.setLocale(const Locale('en'));
    await n.setThemeMode(ThemeMode.dark);
    await n.setLocale(null);
    await n.setThemeMode(ThemeMode.system);
    expect(prefs.getString('settings.locale'), isNull);
    final s = makeContainer(prefs: prefs).read(settingsProvider);
    expect((s.locale, s.themeMode), (null, ThemeMode.system));
  });

  test('saved values that mean nothing are ignored', () async {
    final prefs = MemoryPrefs();
    await prefs.setString('settings.locale', 'xx');
    await prefs.setString('settings.theme', 'sepia');
    final s = makeContainer(prefs: prefs).read(settingsProvider);
    expect((s.locale, s.themeMode), (null, ThemeMode.system));
  });

  testWidgets('changing the language changes the screen at once', (t) async {
    await pumpApp(t, location: Routes.settings);
    await t.pumpAndSettle();
    await t.tap(find.text('Idioma'));
    await t.pumpAndSettle();
    await t.tap(find.text('English'));
    await t.pumpAndSettle();
    expect(find.text('Settings'), findsOneWidget);
  });

  testWidgets('the language can go back to the one of the phone', (t) async {
    final c = await pumpApp(t, location: Routes.settings);
    await c.read(settingsProvider.notifier).setLocale(const Locale('en'));
    await t.pumpAndSettle();
    await _open(t, 'Language');
    await t.tap(find.widgetWithText(ListTile, 'System').last);
    await t.pumpAndSettle();
    expect(c.read(settingsProvider).locale, isNull);
    expect(find.text('Configuración'), findsOneWidget);
  });

  testWidgets('picking the current choice only closes the list', (t) async {
    final c = await pumpApp(t, location: Routes.settings);
    await _open(t, 'Idioma');
    await t.tap(find.widgetWithText(ListTile, 'Sistema').last);
    await t.pumpAndSettle();
    expect(find.byType(SimpleDialog), findsNothing);
    expect(c.read(settingsProvider).locale, isNull);
  });

  testWidgets('closing the choices changes nothing', (t) async {
    final c = await pumpApp(t, location: Routes.settings);
    await c.read(settingsProvider.notifier).setThemeMode(ThemeMode.dark);
    await t.pumpAndSettle();
    await _open(t, 'Apariencia');
    await t.tapAt(const Offset(5, 5));
    await t.pumpAndSettle();
    expect(find.byType(SimpleDialog), findsNothing);
    expect(c.read(settingsProvider).themeMode, ThemeMode.dark);
  });

  testWidgets('the appearance changes at once', (t) async {
    await pumpApp(t, location: Routes.settings);
    expect(_brightness(t), Brightness.light);
    await _open(t, 'Apariencia');
    await t.tap(find.text('Oscuro'));
    await t.pumpAndSettle();
    expect(_brightness(t), Brightness.dark);
    await _open(t, 'Apariencia');
    await t.tap(find.text('Claro'));
    await t.pumpAndSettle();
    expect(_brightness(t), Brightness.light);
  });

  testWidgets('a phone in another language gets Spanish', (t) async {
    await pumpApp(t, location: Routes.settings);
    await _setPhoneLanguage(t, 'fr');
    expect(find.text('Configuración'), findsOneWidget);
    expect(find.text('Idioma'), findsOneWidget);
  });

  testWidgets('a phone in English gets English', (t) async {
    await pumpApp(t, location: Routes.settings);
    await _setPhoneLanguage(t, 'en');
    expect(find.text('Settings'), findsOneWidget);
    expect(find.text('Language'), findsOneWidget);
  });

  testWidgets('about shows the version and opens the licenses', (t) async {
    await pumpApp(t, location: Routes.settings);
    expect(find.text('Versión 1.2.3'), findsOneWidget);
    await t.tap(find.text('Acerca de'));
    await t.pumpAndSettle();
    final page = t.widget<LicensePage>(find.byType(LicensePage));
    expect(page.applicationName, 'AulasVirtuales');
    expect(page.applicationVersion, '1.2.3');
  });

  testWidgets('works with a very large font on a small phone', (t) async {
    t.view.physicalSize = const Size(320, 480);
    t.view.devicePixelRatio = 1;
    t.platformDispatcher.textScaleFactorTestValue = 3;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);
    final c = await pumpApp(t, location: Routes.settings);
    await t.scrollUntilVisible(find.text('Apariencia'), 100);
    await _open(t, 'Apariencia');
    await t.ensureVisible(find.text('Oscuro'));
    await t.pumpAndSettle();
    await t.tap(find.text('Oscuro'));
    await t.pumpAndSettle();
    expect(c.read(settingsProvider).themeMode, ThemeMode.dark);
    expect(t.takeException(), isNull);
  });
}
