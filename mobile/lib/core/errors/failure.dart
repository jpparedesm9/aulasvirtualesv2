/// File: failure.dart
///
/// The one error type that crosses the app: what went wrong, in terms a screen
/// can explain.
library;

/// Class: FailureKind
///
/// The situations the app tells apart.
enum FailureKind {
  offline,
  institutionNotFound,
  serviceUnavailable,
  maintenance,
  rateLimited,
  invalidCredentials,
  accountLocked,
  accountSuspended,
  unauthorized,
  sessionExpired,
  sso,
  unknown,
}

/// Class: Failure
///
/// A request that did not succeed. It carries no server text: the message for
/// the person comes from `failureMessage`.
class Failure implements Exception {
  const Failure(this.kind, {this.code, this.retryAfter});

  /// Variable: kind
  ///
  /// What happened.
  final FailureKind kind;

  /// Variable: code
  ///
  /// Error code of the server, when it sent one. For `FailureKind.sso` it is
  /// the reason of the provider sign-in, such as `not_registered`.
  final String? code;

  /// Variable: retryAfter
  ///
  /// How long to wait before trying again; set for `FailureKind.rateLimited`.
  final Duration? retryAfter;
}
