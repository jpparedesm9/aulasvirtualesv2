/// File: accounts_controller_test.dart
///
/// The saved institutions: identity, persistence and removal.
library;

import 'package:app/core/session/account.dart';
import 'package:app/core/session/accounts_controller.dart';
import 'package:app/core/session/institution_brand.dart';
import 'package:app/core/storage/prefs.dart';
import 'package:app/core/storage/secret_store.dart';
import 'package:flutter_test/flutter_test.dart';

import '../../support/harness.dart';

void main() {
  const brand = InstitutionBrand(tenantId: 't1', name: 'Colegio San Marcos');

  test('connecting a saved institution again does not duplicate it', () async {
    final c = makeContainer();
    final first = await c
        .read(accountsProvider.notifier)
        .addInstitution(Uri.parse('https://inst.test'), brand);
    final again = await c
        .read(accountsProvider.notifier)
        .addInstitution(Uri.parse('https://inst.test'), brand);
    expect(again.id, first.id);
    expect(c.read(accountsProvider).accounts, hasLength(1));
  });

  test('connecting again updates the brand and keeps the session', () async {
    final c = makeContainer(
      accounts: [fakeAccount(status: AccountStatus.signedIn, userName: 'Ana')],
    );
    final again = await c
        .read(accountsProvider.notifier)
        .addInstitution(
          Uri.parse('https://inst.test/login'),
          const InstitutionBrand(
            tenantId: 't1',
            name: 'San Marcos',
            logoUrl: 'https://cdn.test/l.png',
          ),
        );
    expect(again.id, 'a1');
    expect(again.institutionName, 'San Marcos');
    expect(again.logoUrl, 'https://cdn.test/l.png');
    expect(again.status, AccountStatus.signedIn);
    expect(again.userName, 'Ana');
  });

  test(
    'another host claiming the same institution never inherits the session',
    () async {
      final c = makeContainer(
        accounts: [fakeAccount(status: AccountStatus.signedIn)],
      );
      final other = await c
          .read(accountsProvider.notifier)
          .addInstitution(Uri.parse('https://evil.test'), brand);
      expect(other.id, isNot('a1'));
      expect(other.status, AccountStatus.signedOut);
      expect(c.read(accountsProvider).byId('a1')!.origin, 'https://inst.test');
      expect(c.read(accountsProvider).active!.id, other.id);
    },
  );

  test('a host that now serves another institution starts over', () async {
    final secrets = MemorySecretStore();
    await secrets.write('refresh.a1', 'r1');
    final c = makeContainer(
      accounts: [fakeAccount(status: AccountStatus.signedIn)],
      secrets: secrets,
    );
    final replaced = await c
        .read(accountsProvider.notifier)
        .addInstitution(
          Uri.parse('https://inst.test'),
          const InstitutionBrand(tenantId: 't2', name: 'Otro'),
        );
    expect(replaced.id, isNot('a1'));
    expect(replaced.status, AccountStatus.signedOut);
    expect(c.read(accountsProvider).accounts.single.id, replaced.id);
    expect(await secrets.read('refresh.a1'), isNull);
  });

  test('accounts survive a restart', () async {
    final prefs = MemoryPrefs();
    await makeContainer(prefs: prefs)
        .read(accountsProvider.notifier)
        .addInstitution(Uri.parse('https://inst.test'), brand);
    expect(
      makeContainer(prefs: prefs)
          .read(accountsProvider)
          .accounts
          .single
          .institutionName,
      'Colegio San Marcos',
    );
  });

  test('the session state and the active account survive a restart', () async {
    final prefs = MemoryPrefs();
    final c = makeContainer(
      accounts: [
        fakeAccount(),
        fakeAccount(id: 'b', origin: 'https://b.test'),
      ],
      prefs: prefs,
    );
    final accounts = c.read(accountsProvider.notifier);
    await accounts.markSignedIn('b', userId: 'u2', userName: 'Ana');
    await accounts.select('b');
    final restored = makeContainer(prefs: prefs).read(accountsProvider);
    expect(restored.active!.id, 'b');
    expect(restored.active!.status, AccountStatus.signedIn);
    expect((restored.active!.userId, restored.active!.userName), ('u2', 'Ana'));
    expect(restored.byId('a1')!.status, AccountStatus.signedOut);
  });

  test('corrupt preferences give an empty list, not a crash', () async {
    for (final corrupt in ['{not json', '{}', '[1]', '[{"id":7}]']) {
      final prefs = MemoryPrefs();
      await prefs.setString('accounts.v1', corrupt);
      expect(
        makeContainer(prefs: prefs).read(accountsProvider).accounts,
        isEmpty,
        reason: corrupt,
      );
    }
  });

  test('signing out forgets the person and expiring does not', () async {
    final c = makeContainer(
      accounts: [fakeAccount(status: AccountStatus.signedIn, userName: 'Ana')],
    );
    final accounts = c.read(accountsProvider.notifier);
    await accounts.markExpired('a1');
    expect(c.read(accountsProvider).active!.status, AccountStatus.expired);
    expect(c.read(accountsProvider).active!.userName, 'Ana');
    await accounts.markSignedOut('a1');
    final signedOut = c.read(accountsProvider).active!;
    expect(signedOut.status, AccountStatus.signedOut);
    expect((signedOut.userId, signedOut.userName), (null, null));
  });

  test('removing an account deletes its refresh token', () async {
    final secrets = MemorySecretStore();
    await secrets.write('refresh.a1', 'r1');
    final c = makeContainer(accounts: [fakeAccount()], secrets: secrets);
    await c.read(accountsProvider.notifier).remove('a1');
    expect(await secrets.read('refresh.a1'), isNull);
  });

  test('an account can be removed when the secure store is broken', () async {
    final c = makeContainer(
      accounts: [fakeAccount()],
      secrets: ThrowingSecretStore(),
    );
    await c.read(accountsProvider.notifier).remove('a1');
    expect(c.read(accountsProvider).accounts, isEmpty);
  });

  test('the only account left is the active one', () async {
    final c = makeContainer(
      accounts: [
        fakeAccount(),
        fakeAccount(id: 'b', origin: 'https://b.test'),
      ],
    );
    await c.read(accountsProvider.notifier).remove('a1');
    expect(c.read(accountsProvider).active!.id, 'b');
  });

  test('saving does not bring back a removed account', () async {
    final c = makeContainer(accounts: [fakeAccount()]);
    final accounts = c.read(accountsProvider.notifier);
    final stale = c.read(accountsProvider).active!;
    await accounts.remove('a1');
    await accounts.save(stale);
    expect(c.read(accountsProvider).accounts, isEmpty);
  });
}
