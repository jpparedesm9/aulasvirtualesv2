/// File: guard_test.dart
///
/// Where the app opens and which screens need a session.
library;

import 'package:app/core/router/guard.dart';
import 'package:app/core/router/routes.dart';
import 'package:app/core/session/account.dart';
import 'package:app/core/session/accounts_controller.dart';
import 'package:flutter_test/flutter_test.dart';

import '../../support/harness.dart';

void main() {
  final inA = fakeAccount(status: AccountStatus.signedIn),
      outB = fakeAccount(id: 'b', origin: 'https://b.test');

  test('start screen', () {
    expect(startLocation(const AccountsState([], null)), Routes.connect);
    expect(startLocation(AccountsState([inA], 'a1')), Routes.home);
    expect(startLocation(AccountsState([outB], 'b')), Routes.institutions);
    expect(
      startLocation(AccountsState([inA, outB], 'a1')),
      Routes.institutions,
    );
  });

  test('guard', () {
    expect(guard(Routes.home, AccountsState([outB], 'b')), Routes.login);
    expect(guard(Routes.login, AccountsState([inA], 'a1')), Routes.home);
    expect(guard(Routes.login, const AccountsState([], null)), Routes.connect);
    expect(guard(Routes.settings, const AccountsState([], null)), isNull);
  });

  test('home without an active account goes to the start screen', () {
    expect(guard(Routes.home, const AccountsState([], null)), Routes.connect);
    expect(
      guard(Routes.home, AccountsState([inA, outB], null)),
      Routes.institutions,
    );
    expect(
      guard(Routes.login, AccountsState([inA, outB], null)),
      Routes.institutions,
    );
  });

  test('guard lets through what is allowed', () {
    expect(guard(Routes.home, AccountsState([inA], 'a1')), isNull);
    expect(guard(Routes.login, AccountsState([outB], 'b')), isNull);
  });
}
