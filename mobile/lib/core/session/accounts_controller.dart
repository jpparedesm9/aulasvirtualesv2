/// File: accounts_controller.dart
///
/// The list of saved institutions and which one is active.
library;

import 'dart:convert';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:uuid/uuid.dart';

import '../storage/prefs.dart';
import '../storage/secret_store.dart';
import 'account.dart';
import 'institution_brand.dart';

/// Preference holding the accounts, as a JSON list.
const _accountsKey = 'accounts.v1';

/// Preference holding the id of the active account.
const _activeKey = 'accounts.active';

/// Class: AccountsState
///
/// The saved accounts and the active one.
class AccountsState {
  const AccountsState(this.accounts, this.activeId);

  /// Variable: accounts
  ///
  /// In the order they were added.
  final List<Account> accounts;

  /// Variable: activeId
  ///
  /// Id of the account in use, if one was chosen.
  final String? activeId;

  /// Function: active
  ///
  /// The account in use, or null.
  Account? get active => activeId == null ? null : byId(activeId!);

  /// Function: byId
  ///
  /// The account with that id, or null.
  Account? byId(String id) => accounts.where((a) => a.id == id).firstOrNull;
}

/// Class: AccountsController
///
/// Changes the saved accounts. Every change is visible in the state as soon as
/// the method is called, before its future completes; `SessionManager` relies
/// on that to never write the token of an account that is gone.
class AccountsController extends Notifier<AccountsState> {
  /// Function: build
  ///
  /// Reads the saved accounts. Preferences that cannot be read give an empty
  /// list.
  @override
  AccountsState build() {
    final prefs = ref.watch(prefsProvider);
    return _stateOf(
      _decode(prefs.getString(_accountsKey)),
      prefs.getString(_activeKey),
    );
  }

  /// Function: addInstitution
  ///
  /// Saves an institution and makes it active. There is one account per origin:
  /// connecting it again updates its brand and keeps the session, unless the
  /// host now serves another institution, which replaces the account. Another
  /// origin is always another account, whatever institution it claims to be.
  ///
  /// Parameters:
  ///
  ///    origin - Address of the institution; only scheme, host and port count.
  ///    brand - What that address said about itself.
  ///
  /// Returns:
  ///
  ///    The account.
  Future<Account> addInstitution(Uri origin, InstitutionBrand brand) async {
    final address = origin.origin;
    final saved = state.accounts.where((a) => a.origin == address).firstOrNull;
    if (saved != null && saved.tenantId == brand.tenantId) {
      final updated = saved.withBrand(brand);
      await _commit(_replacing(updated), updated.id);
      return updated;
    }
    final account = Account(
      id: const Uuid().v4(),
      origin: address,
      tenantId: brand.tenantId,
      institutionName: brand.name,
      logoUrl: brand.logoUrl,
      themeEtag: brand.themeEtag,
    );
    final committed = _commit([
      ...state.accounts.where((a) => a.id != saved?.id),
      account,
    ], account.id);
    if (saved != null) await _deleteToken(saved.id);
    await committed;
    return account;
  }

  /// Function: select
  ///
  /// Makes an account the active one. An unknown id changes nothing.
  Future<void> select(String id) async {
    if (state.byId(id) == null) return;
    await _commit(state.accounts, id);
  }

  /// Function: save
  ///
  /// Replaces the saved account with the same id. It does not add: an account
  /// removed in the meantime stays removed.
  Future<void> save(Account account) async {
    if (state.byId(account.id) == null) return;
    await _commit(_replacing(account), state.activeId);
  }

  /// Function: remove
  ///
  /// Forgets an account and deletes its refresh token.
  Future<void> remove(String id) async {
    final committed = _commit([
      ...state.accounts.where((a) => a.id != id),
    ], state.activeId);
    await _deleteToken(id);
    await committed;
  }

  /// Function: markSignedIn
  ///
  /// Records who signed in to an account.
  ///
  /// Returns:
  ///
  ///    The updated account.
  ///
  /// Throws:
  ///
  ///    A `StateError` when there is no account with that id.
  Future<Account> markSignedIn(
    String id, {
    required String userId,
    required String userName,
  }) async {
    final account = state.byId(id);
    if (account == null) throw StateError('No such account');
    final updated = account.copyWith(
      userId: userId,
      userName: userName,
      status: AccountStatus.signedIn,
    );
    await save(updated);
    return updated;
  }

  /// Function: markExpired
  ///
  /// The server no longer accepts the session. The person's name is kept.
  Future<void> markExpired(String id) async {
    final account = state.byId(id);
    if (account == null) return;
    await save(account.copyWith(status: AccountStatus.expired));
  }

  /// Function: markSignedOut
  ///
  /// There is no session and no one's name is kept.
  Future<void> markSignedOut(String id) async {
    final account = state.byId(id);
    if (account == null) return;
    await save(account.signedOut());
  }

  List<Account> _replacing(Account account) => [
    for (final a in state.accounts) a.id == account.id ? account : a,
  ];

  /// Publishes the new state at once and then writes it to preferences.
  Future<void> _commit(List<Account> accounts, String? activeId) {
    final next = _stateOf(accounts, activeId);
    state = next;
    final prefs = ref.read(prefsProvider);
    return Future.wait([
      prefs.setString(
        _accountsKey,
        jsonEncode([for (final a in next.accounts) a.toJson()]),
      ),
      if (next.activeId case final id?)
        prefs.setString(_activeKey, id)
      else
        prefs.remove(_activeKey),
    ]);
  }

  /// Best effort: an account can be removed even if the secure store fails.
  Future<void> _deleteToken(String accountId) async {
    try {
      await ref.read(secretStoreProvider).delete(refreshTokenKey(accountId));
    } catch (_) {
      // The token stays behind under an id that nothing will ask for again.
    }
  }
}

/// The state for a list of accounts: with exactly one, it is the active one;
/// otherwise `activeId` counts only if it is in the list.
AccountsState _stateOf(List<Account> accounts, String? activeId) {
  if (accounts.length == 1) return AccountsState(accounts, accounts.single.id);
  final known = accounts.any((a) => a.id == activeId);
  return AccountsState(accounts, known ? activeId : null);
}

/// The accounts in a saved JSON list; empty when it is absent or unreadable.
List<Account> _decode(String? saved) {
  if (saved == null) return const [];
  try {
    return [
      for (final item in jsonDecode(saved) as List<dynamic>)
        Account.fromJson(item as Map<String, dynamic>),
    ];
  } on FormatException {
    return const [];
  } on TypeError {
    return const [];
  }
}

/// Variable: accountsProvider
///
/// The saved accounts.
final accountsProvider = NotifierProvider<AccountsController, AccountsState>(
  AccountsController.new,
);
