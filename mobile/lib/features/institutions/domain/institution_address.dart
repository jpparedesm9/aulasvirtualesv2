/// File: institution_address.dart
///
/// The address of an institution, as a person types it or as its QR code carries
/// it.
library;

/// An optional `http(s)://`, then everything up to a path, query or fragment.
final _typed = RegExp(r'^(?:https?://)?([^/?#]*)', caseSensitive: false);

/// A host and an optional port. Both cases of each letter are listed because
/// lowercasing first would turn some other characters into ASCII ones.
final _authority = RegExp(r'^([A-Za-z0-9.-]+)(?::([0-9]{1,5}))?$');

/// The start of a web address, which a scanned code must have.
final _webAddress = RegExp(r'^\s*https?://', caseSensitive: false);

/// Function: institutionFromQr
///
/// Reads the text of a scanned code. Unlike a typed address it has to be a web
/// one: a QR code can hold anything, and a lone word in it would otherwise be
/// taken for the name of an institution.
///
/// Parameters:
///
///    raw - Text of the code.
///    baseDomain - As in `parseInstitutionAddress`.
///    allowHttp - As in `parseInstitutionAddress`.
///
/// Returns:
///
///    The origin of the institution, or null when the code does not carry a web
///    address.
Uri? institutionFromQr(
  String raw, {
  required String baseDomain,
  required bool allowHttp,
}) => _webAddress.hasMatch(raw)
    ? parseInstitutionAddress(raw, baseDomain: baseDomain, allowHttp: allowHttp)
    : null;

/// Function: parseInstitutionAddress
///
/// Reads an address typed by a person, with or without scheme, path or trailing
/// dot. A single label such as `micolegio` is completed with the base domain;
/// `localhost` is a host already and is left as it is.
///
/// This is the only place that decides the scheme of API calls: it is always
/// `https`, whatever was typed, except for a local host when `allowHttp`.
///
/// Parameters:
///
///    input - What the person typed.
///    baseDomain - Domain of a single label, with a port if it needs one.
///    allowHttp - Whether `localhost` and `*.localhost` are reached over `http`.
///
/// Returns:
///
///    The origin (scheme, host and port), or null when the input is not an
///    address.
Uri? parseInstitutionAddress(
  String input, {
  required String baseDomain,
  required bool allowHttp,
}) {
  final text = input.trim();
  // An `@` means an e-mail address, or credentials before a different host.
  if (text.contains('@') || text.contains(RegExp(r'\s'))) return null;

  final match = _authority.firstMatch(_typed.firstMatch(text)!.group(1)!);
  if (match == null) return null;

  var host = match.group(1)!.toLowerCase();
  if (host.endsWith('.')) host = host.substring(0, host.length - 1);
  if (host.split('.').any((label) => label.isEmpty)) return null;

  var port = match.group(2);
  if (!host.contains('.') && host != 'localhost') {
    final [domain, ...domainPort] = baseDomain.split(':');
    host = '$host.$domain';
    port ??= domainPort.firstOrNull;
  }

  final number = port == null ? null : int.parse(port);
  if (number != null && (number < 1 || number > 65535)) return null;

  final local = host == 'localhost' || host.endsWith('.localhost');
  return Uri(
    scheme: allowHttp && local ? 'http' : 'https',
    host: host,
    port: number,
  );
}
