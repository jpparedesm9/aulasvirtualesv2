/// File: failure_messages.dart
///
/// The text shown to the person for each `Failure`.
library;

import '../l10n/gen/app_localizations.dart';
import 'failure.dart';

/// Function: failureMessage
///
/// Translates a failure.
///
/// Parameters:
///
///    l10n - Texts in the language of the person.
///    f - The failure to explain.
///
/// Returns:
///
///    A message ready to show.
String failureMessage(AppLocalizations l10n, Failure f) => switch (f.kind) {
  FailureKind.offline => l10n.errorOffline,
  FailureKind.institutionNotFound => l10n.errorInstitutionNotFound,
  FailureKind.serviceUnavailable => l10n.errorServiceUnavailable,
  FailureKind.maintenance => l10n.errorMaintenance,
  FailureKind.rateLimited => l10n.errorRateLimited(
    (f.retryAfter ?? const Duration(seconds: 60)).inSeconds,
  ),
  FailureKind.invalidCredentials => l10n.errorInvalidCredentials,
  FailureKind.accountLocked => l10n.errorAccountLocked,
  FailureKind.accountSuspended => l10n.errorAccountSuspended,
  FailureKind.unauthorized || FailureKind.sessionExpired => l10n.sessionExpired,
  FailureKind.sso => _ssoMessage(l10n, f.code),
  FailureKind.unknown => l10n.errorUnknown,
};

/// The text for the reason a Google or Microsoft sign-in was refused.
String _ssoMessage(AppLocalizations l10n, String? reason) => switch (reason) {
  'not_registered' => l10n.ssoNotRegistered,
  'suspended' => l10n.errorAccountSuspended,
  'pending' => l10n.ssoPending,
  'no_seats' => l10n.ssoNoSeats,
  'linked_elsewhere' => l10n.ssoLinkedElsewhere,
  'domain_not_allowed' => l10n.ssoDomainNotAllowed,
  'not_enabled' => l10n.ssoNotEnabled,
  _ => l10n.ssoFailed,
};
