/// File: app_router_test.dart
///
/// Which screen the whole app opens on, and where it goes when a session ends.
library;

import 'package:app/core/session/account.dart';
import 'package:app/core/session/accounts_controller.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

import 'support/fake_server.dart';
import 'support/harness.dart';

void main() {
  testWidgets('no institutions: connect', (t) async {
    await pumpApp(t);
    await t.pumpAndSettle();
    expect(find.byKey(const Key('address-field')), findsOneWidget);
  });

  testWidgets('one signed in: straight to home, even with no network', (
    t,
  ) async {
    final server = FakeServer()
      ..on('GET', 'public/tenant', (_) => FakeReply.offline())
      ..on('GET', 'public/theme', (_) => FakeReply.offline());
    await pumpApp(
      t,
      accounts: [fakeAccount(status: AccountStatus.signedIn, userName: 'Ana')],
      server: server,
    );
    await t.pumpAndSettle();
    expect(find.text('Hola, Ana'), findsOneWidget);
  });

  testWidgets('one without a session: the list', (t) async {
    await pumpApp(t, accounts: [fakeAccount()]);
    expect(find.text('Tus instituciones'), findsOneWidget);
    expect(find.byKey(const Key('row-a1')), findsOneWidget);
  });

  testWidgets('a session that expires while on home goes to that login', (
    t,
  ) async {
    final c = await pumpApp(
      t,
      accounts: [fakeAccount(status: AccountStatus.signedIn, userName: 'Ana')],
    );
    await c.read(accountsProvider.notifier).markExpired('a1');
    await t.pumpAndSettle();
    expect(find.byKey(const Key('login-user')), findsOneWidget);
  });
}
