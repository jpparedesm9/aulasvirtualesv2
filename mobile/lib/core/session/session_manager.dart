/// File: session_manager.dart
///
/// The tokens of each account. The access token lives only in memory; the
/// refresh token, only in the secure store.
///
/// The server rotates the refresh token on every use and takes a second use of
/// the same one as theft, so there is never more than one refresh in flight per
/// account.
library;

import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../errors/failure.dart';
import '../network/api_client.dart';
import '../storage/secret_store.dart';
import 'account.dart';
import 'accounts_controller.dart';

/// Class: Tokens
///
/// The pair the server gives on sign-in and on each refresh.
class Tokens {
  const Tokens({required this.accessToken, required this.refreshToken});

  /// Function: fromJson
  ///
  /// Reads the pair from an answer of the server.
  ///
  /// Throws:
  ///
  ///    `Failure` when either token is missing.
  factory Tokens.fromJson(Map<String, dynamic> json) => switch (json) {
    {
      'accessToken': final String accessToken,
      'refreshToken': final String refreshToken,
    } =>
      Tokens(accessToken: accessToken, refreshToken: refreshToken),
    _ => throw const Failure(FailureKind.unknown),
  };

  /// Variable: accessToken
  ///
  /// Short-lived token that authorizes requests.
  final String accessToken;

  /// Variable: refreshToken
  ///
  /// Single-use token that obtains the next pair.
  final String refreshToken;
}

/// Class: SessionManager
///
/// Opens, renews and closes the session of each account.
///
/// Whatever was under way when a session ends (a sign-out, a removal, a newer
/// sign-in) is discarded when it comes back, so it cannot write a token again.
/// For that, the secure store is written with nothing awaited since the last
/// check, and whoever ends a session changes its state before deleting the
/// token.
class SessionManager {
  SessionManager(this._ref);

  final Ref _ref;

  final _accessTokens = <String, String>{};
  final _refreshes = <String, Future<String>>{};

  /// How many times the session of each account was replaced or closed.
  final _generations = <String, int>{};

  AccountsController get _accounts => _ref.read(accountsProvider.notifier);

  SecretStore get _secrets => _ref.read(secretStoreProvider);

  /// Function: completeSignIn
  ///
  /// Opens a session with the tokens a sign-in returned.
  ///
  /// Parameters:
  ///
  ///    accountId - The account that signed in.
  ///    tokens - What the server of that account returned.
  ///
  /// Returns:
  ///
  ///    The account, signed in.
  ///
  /// Throws:
  ///
  ///    `Failure` when the session could not be opened; no token is kept.
  Future<Account> completeSignIn(String accountId, Tokens tokens) async {
    final account = _find(accountId);
    if (account == null) throw const Failure(FailureKind.unknown);
    final generation = _newGeneration(accountId);
    bool superseded() =>
        _generations[accountId] != generation || _find(accountId) == null;

    try {
      await _secrets.write(refreshTokenKey(accountId), tokens.refreshToken);
    } catch (_) {
      await _forget(accountId);
    }
    try {
      final me = await _client(account)
          .get('auth/me', bearer: tokens.accessToken);
      final json = me.json;
      final id = json['id'];
      final name = json['displayName'];
      if (id is! String || name is! String) {
        throw const Failure(FailureKind.unknown);
      }
      if (superseded()) throw const Failure(FailureKind.sessionExpired);
      _accessTokens[accountId] = tokens.accessToken;
      return await _accounts.markSignedIn(
        accountId,
        userId: id,
        userName: name,
      );
    } on Failure {
      // Whatever replaced this sign-in has already dealt with the token.
      if (!superseded()) await _deleteToken(accountId);
      rethrow;
    }
  }

  /// Function: accessToken
  ///
  /// The access token of an account, obtaining one if there is none in memory.
  ///
  /// Throws:
  ///
  ///    `Failure` of kind `sessionExpired` when the account has no session, or
  ///    any other kind when it could not be reached.
  Future<String> accessToken(String accountId) async {
    _signedIn(accountId);
    return _accessTokens[accountId] ?? await refresh(accountId);
  }

  /// Function: refresh
  ///
  /// Obtains a new pair of tokens. Calls made while one is in flight share it.
  /// The new refresh token is stored before the access token is returned.
  ///
  /// Parameters:
  ///
  ///    accountId - The account.
  ///    stale - The access token the server rejected. If it has already been
  ///    replaced, the current one is returned without asking again.
  ///
  /// Returns:
  ///
  ///    The access token.
  ///
  /// Throws:
  ///
  ///    `Failure`. Kind `sessionExpired` means the person has to sign in again;
  ///    any other leaves the account as it was.
  Future<String> refresh(String accountId, {String? stale}) async {
    _signedIn(accountId);
    final current = _accessTokens[accountId];
    if (stale != null && current != null && current != stale) return current;
    return _refreshes[accountId] ??= _startRefresh(accountId);
  }

  /// Function: signOut
  ///
  /// Closes the session. The phone is cleared first and always; then the server
  /// is asked to revoke the refresh token, and a failure there is ignored.
  Future<void> signOut(String accountId) async {
    final revoke = await _clear(accountId);
    await revoke();
  }

  /// Function: removeAccount
  ///
  /// Closes the session and forgets the institution. It completes as soon as the
  /// phone is cleared; the server is asked to revoke the refresh token behind.
  Future<void> removeAccount(String accountId) async {
    // In this order: removing deletes the token the revoke needs.
    final revoke = await _clear(accountId);
    unawaited(revoke());
    await _accounts.remove(accountId);
  }

  /// Removes the session from the phone.
  ///
  /// Returns what is left to do, asking the server to revoke it, which keeps its
  /// own copy of the refresh token.
  Future<Future<void> Function()> _clear(String accountId) async {
    Future<void> nothing() async {}
    final account = _find(accountId);
    if (account == null) return nothing;
    final accessToken = _accessTokens[accountId];
    _newGeneration(accountId);
    final marked = _accounts.markSignedOut(accountId);
    final refreshToken = await _readToken(accountId);
    await _deleteToken(accountId);
    await marked;
    if (refreshToken == null) return nothing;
    final client = _client(account);
    return () => _revoke(client, refreshToken, accessToken);
  }

  Future<String> _startRefresh(String accountId) {
    late final Future<String> flight;
    flight = _refresh(accountId).whenComplete(() {
      // A block body: returning the removed future would wait for itself.
      if (identical(_refreshes[accountId], flight)) {
        _refreshes.remove(accountId);
      }
    });
    return flight;
  }

  Future<String> _refresh(String accountId) async {
    final account = _signedIn(accountId);
    final generation = _generations[accountId];
    void ensureSameSession() {
      if (_generations[accountId] != generation) {
        throw const Failure(FailureKind.sessionExpired);
      }
      _signedIn(accountId);
    }

    final stored = await _readToken(accountId);
    ensureSameSession();
    if (stored == null) await _forget(accountId);

    final Tokens tokens;
    try {
      final response = await _client(account)
          .post('auth/refresh', body: {'refreshToken': stored});
      tokens = Tokens.fromJson(response.json);
    } on Failure catch (failure) {
      ensureSameSession();
      if (failure.kind == FailureKind.sessionExpired) {
        _accessTokens.remove(accountId);
        final marked = _accounts.markExpired(accountId);
        await _deleteToken(accountId);
        await marked;
      }
      rethrow;
    }

    ensureSameSession();
    try {
      await _secrets.write(refreshTokenKey(accountId), tokens.refreshToken);
    } catch (_) {
      ensureSameSession();
      await _forget(accountId);
    }
    ensureSameSession();
    return _accessTokens[accountId] = tokens.accessToken;
  }

  /// Revokes a refresh token on the server, as far as possible. The route asks
  /// for an access token; when there is no valid one, a last refresh gets it and
  /// the pair that refresh returns is the one revoked.
  Future<void> _revoke(
    ApiClient client,
    String refreshToken,
    String? accessToken,
  ) async {
    try {
      try {
        await client.post(
          'auth/logout',
          body: {'refreshToken': refreshToken},
          bearer: accessToken,
        );
      } on Failure catch (failure) {
        if (failure.kind != FailureKind.unauthorized) rethrow;
        final renewed = Tokens.fromJson(
          (await client.post(
            'auth/refresh',
            body: {'refreshToken': refreshToken},
          )).json,
        );
        await client.post(
          'auth/logout',
          body: {'refreshToken': renewed.refreshToken},
          bearer: renewed.accessToken,
        );
      }
    } on Failure {
      // The phone no longer has the token; on the server it expires by itself.
    }
  }

  Account? _find(String accountId) =>
      _ref.read(accountsProvider).byId(accountId);

  /// The account, if it has a session; otherwise throws.
  Account _signedIn(String accountId) {
    final account = _find(accountId);
    if (account == null || account.status != AccountStatus.signedIn) {
      _accessTokens.remove(accountId);
      throw const Failure(FailureKind.sessionExpired);
    }
    return account;
  }

  /// The client of the host that issued the tokens of this account.
  ApiClient _client(Account account) =>
      _ref.read(apiClientProvider(account.origin));

  /// Discards what is in memory and detaches whatever is under way.
  int _newGeneration(String accountId) {
    _accessTokens.remove(accountId);
    _refreshes.remove(accountId);
    return _generations[accountId] = (_generations[accountId] ?? 0) + 1;
  }

  /// The phone cannot keep this session: signs the account out and throws.
  Future<Never> _forget(String accountId) async {
    _accessTokens.remove(accountId);
    final marked = _accounts.markSignedOut(accountId);
    await _deleteToken(accountId);
    await marked;
    throw const Failure(FailureKind.sessionExpired);
  }

  /// The stored refresh token; null also when the secure store fails.
  Future<String?> _readToken(String accountId) async {
    try {
      return await _secrets.read(refreshTokenKey(accountId));
    } catch (_) {
      return null;
    }
  }

  Future<void> _deleteToken(String accountId) async {
    try {
      await _secrets.delete(refreshTokenKey(accountId));
    } catch (_) {
      // The account no longer counts as signed in, so it will not be read.
    }
  }
}

/// Variable: sessionManagerProvider
///
/// The one `SessionManager`. It watches nothing, so it is never rebuilt and its
/// tokens and refreshes in flight are not lost.
final sessionManagerProvider = Provider<SessionManager>(SessionManager.new);
