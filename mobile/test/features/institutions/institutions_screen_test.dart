/// File: institutions_screen_test.dart
///
/// The list of saved institutions: entering one, adding one and removing one.
library;

import 'dart:async';

import 'package:app/core/router/routes.dart';
import 'package:app/core/session/account.dart';
import 'package:app/core/session/accounts_controller.dart';
import 'package:app/core/storage/secret_store.dart';
import 'package:app/core/theme/app_colors.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

import '../../support/fake_server.dart';
import '../../support/harness.dart';

final three = [
  fakeAccount(status: AccountStatus.signedIn, userName: 'Ana Pérez'),
  fakeAccount(
    id: 'a2',
    origin: 'https://b.test',
    name: 'Instituto Técnico',
    status: AccountStatus.expired,
  ),
  fakeAccount(id: 'a3', origin: 'https://c.test', name: 'Academia Norte'),
];

/// Opens the menu of a row and picks «Quitar institución».
Future<void> _ask(WidgetTester t, String id) async {
  await t.tap(find.byKey(Key('menu-$id')));
  await t.pumpAndSettle();
  await t.tap(find.text('Quitar institución'));
  await t.pumpAndSettle();
}

/// A secure store that takes a while to answer a read, and answers with what it
/// holds by then.
class _SlowReadStore extends MemorySecretStore {
  @override
  Future<String?> read(String k) async {
    await Future<void>.delayed(const Duration(seconds: 1));
    return super.read(k);
  }
}

void main() {
  testWidgets('shows who is signed in where', (t) async {
    await pumpApp(t, accounts: three, location: Routes.institutions);
    await t.pumpAndSettle();
    for (final text in ['Ana Pérez', 'Sesión vencida', 'Sin sesión']) {
      expect(find.text(text), findsOneWidget);
    }
  });

  testWidgets('an expired session is shown in the warning color', (t) async {
    await pumpApp(t, accounts: three, location: Routes.institutions);
    expect(
      t.widget<Text>(find.text('Sesión vencida')).style?.color,
      AppColors.light.warning,
    );
    expect(t.widget<Text>(find.text('Sin sesión')).style?.color, isNull);
  });

  testWidgets('an expired one opens its login', (t) async {
    await pumpApp(t, accounts: three, location: Routes.institutions);
    await t.pumpAndSettle();
    await t.tap(find.byKey(const Key('row-a2')));
    await t.pumpAndSettle();
    expect(find.byKey(const Key('login-user')), findsOneWidget);
  });

  testWidgets('a signed-in one opens its home and becomes active', (t) async {
    final c = await pumpApp(
      t,
      accounts: [
        fakeAccount(),
        fakeAccount(
          id: 'a2',
          origin: 'https://b.test',
          status: AccountStatus.signedIn,
          userName: 'Luis',
        ),
      ],
      location: Routes.institutions,
    );
    await t.tap(find.byKey(const Key('row-a2')));
    await t.pumpAndSettle();
    expect(find.text('Hola, Luis'), findsOneWidget);
    expect(c.read(accountsProvider).activeId, 'a2');
  });

  testWidgets('removing asks first', (t) async {
    final c = await pumpApp(t, accounts: three, location: Routes.institutions);
    await t.pumpAndSettle();
    await _ask(t, 'a3');
    expect(find.text('¿Quitar Academia Norte de este teléfono?'), findsOne);
    await t.tap(find.text('Cancelar'));
    await t.pumpAndSettle();
    expect(c.read(accountsProvider).accounts, hasLength(3));
    await _ask(t, 'a3');
    await t.tap(find.text('Quitar'));
    await t.pumpAndSettle();
    expect(c.read(accountsProvider).accounts, hasLength(2));
    expect(find.byKey(const Key('row-a3')), findsNothing);
  });

  testWidgets('removing revokes its refresh token on the server', (t) async {
    final server = FakeServer()
      ..on('POST', 'auth/logout', (_) => FakeReply.html('', status: 204));
    // Slow on purpose: the token must be read before the removal deletes it.
    final secrets = _SlowReadStore();
    await secrets.write('refresh.a1', 'r1');
    final c = await pumpApp(
      t,
      accounts: three,
      server: server,
      secrets: secrets,
      location: Routes.institutions,
    );
    await _ask(t, 'a1');
    await t.tap(find.text('Quitar'));
    await t.pumpAndSettle(const Duration(seconds: 2));
    final logout = server.requests.singleWhere(
      (r) => r.uri.path.endsWith('auth/logout'),
    );
    expect(logout.uri.host, 'inst.test');
    expect(logout.data, {'refreshToken': 'r1'});
    expect(c.read(accountsProvider).byId('a1'), isNull);
  });

  testWidgets('removing the last one leads to connect without waiting for the '
      'server', (t) async {
    final answer = Completer<FakeReply>();
    final server = FakeServer()
      ..on('POST', 'auth/logout', (_) => answer.future);
    final secrets = MemorySecretStore();
    await secrets.write('refresh.a1', 'r1');
    final c = await pumpApp(
      t,
      accounts: [fakeAccount(status: AccountStatus.signedIn, userName: 'Ana')],
      server: server,
      secrets: secrets,
      location: Routes.institutions,
    );
    await _ask(t, 'a1');
    await t.tap(find.text('Quitar'));
    await t.pumpAndSettle();
    expect(find.byKey(const Key('address-field')), findsOneWidget);
    expect(c.read(accountsProvider).accounts, isEmpty);
    expect(await secrets.read('refresh.a1'), isNull);
    expect(server.count('POST', 'auth/logout'), 1);
    answer.complete(FakeReply.html('', status: 204));
    await t.pumpAndSettle();
  });

  testWidgets('add opens connect, and there is a way back', (t) async {
    await pumpApp(t, accounts: three, location: Routes.institutions);
    await t.tap(find.byKey(const Key('add-institution')));
    await t.pumpAndSettle();
    expect(find.byKey(const Key('address-field')), findsOneWidget);
    // Not `pageBack`, which looks for the back button of another library.
    await t.tap(find.byType(BackButton));
    await t.pumpAndSettle();
    expect(find.text('Tus instituciones'), findsOneWidget);
  });

  testWidgets('the gear opens the settings', (t) async {
    await pumpApp(t, accounts: three, location: Routes.institutions);
    await t.tap(find.byTooltip('Configuración'));
    await t.pumpAndSettle();
    expect(find.text('Configuración'), findsOneWidget);
  });

  testWidgets('its controls are big enough to touch and named', (t) async {
    final semantics = t.ensureSemantics();
    await pumpApp(t, accounts: three, location: Routes.institutions);
    expect(find.byTooltip('Opciones de Academia Norte'), findsOneWidget);
    await expectLater(t, meetsGuideline(androidTapTargetGuideline));
    await expectLater(t, meetsGuideline(labeledTapTargetGuideline));
    semantics.dispose();
  });

  testWidgets('scrolls with large text on a small phone', (t) async {
    t.view.physicalSize = const Size(320, 568);
    t.view.devicePixelRatio = 1;
    t.platformDispatcher.textScaleFactorTestValue = 2;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);
    await pumpApp(t, accounts: three, location: Routes.institutions);
    await t.scrollUntilVisible(find.byKey(const Key('add-institution')), 200);
    expect(t.takeException(), isNull);
  });
}
