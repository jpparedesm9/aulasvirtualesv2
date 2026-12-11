/// File: institution_api.dart
///
/// The public data of an institution: who it is and how it presents itself.
/// Nobody needs to be signed in to ask.
library;

import '../errors/failure.dart';
import '../network/api_client.dart';
import 'account.dart';
import 'institution_brand.dart';

/// Class: InstitutionApi
///
/// Asks the server of one institution about itself.
class InstitutionApi {
  InstitutionApi(this._client);

  final ApiClient _client;

  /// Function: fetchBrand
  ///
  /// Reads name and logo, which also proves that the host is an institution.
  ///
  /// Returns:
  ///
  ///    The brand.
  ///
  /// Throws:
  ///
  ///    `Failure`; kind `institutionNotFound` when the host answers something
  ///    else than an institution would.
  Future<InstitutionBrand> fetchBrand() async {
    final (id, name) = await _tenant();
    final theme = await _client.get('public/theme');
    return InstitutionBrand(
      tenantId: id,
      name: name,
      logoUrl: _logoUrlOf(theme),
      themeEtag: theme.etag,
    );
  }

  /// Function: refreshBrand
  ///
  /// Asks whether the saved name and logo are still current. The theme is only
  /// sent again when it changed.
  ///
  /// Parameters:
  ///
  ///    account - The saved institution, served by the client of this object.
  ///
  /// Returns:
  ///
  ///    The new brand, or null when name and theme are unchanged.
  ///
  /// Throws:
  ///
  ///    `Failure` when the institution could not be asked.
  Future<InstitutionBrand?> refreshBrand(Account account) async {
    final (id, name) = await _tenant();
    final theme = await _client.get(
      'public/theme',
      ifNoneMatch: account.themeEtag,
    );
    final logoUrl = theme.notModified ? account.logoUrl : _logoUrlOf(theme);
    final etag = theme.notModified ? account.themeEtag : theme.etag;
    if (name == account.institutionName &&
        logoUrl == account.logoUrl &&
        etag == account.themeEtag) {
      return null;
    }
    return InstitutionBrand(
      tenantId: id,
      name: name,
      logoUrl: logoUrl,
      themeEtag: etag,
    );
  }

  /// Identifier and name of the institution.
  Future<(String, String)> _tenant() async {
    final json = (await _client.get('public/tenant')).json;
    final id = json['id'];
    final name = json['name'];
    if (id is! String || id.isEmpty || name is! String || name.trim().isEmpty) {
      throw const Failure(FailureKind.institutionNotFound);
    }
    return (id, name);
  }
}

/// The logo address in a theme, or null when it has none.
String? _logoUrlOf(ApiResponse theme) => switch (theme.json['logoUrl']) {
  final String url when url.isNotEmpty => url,
  _ => null,
};
