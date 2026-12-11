/// File: institution_brand.dart
///
/// How an institution presents itself.
library;

/// Class: InstitutionBrand
///
/// What the server of an institution says about it before anyone signs in.
class InstitutionBrand {
  const InstitutionBrand({
    required this.tenantId,
    required this.name,
    this.logoUrl,
    this.themeEtag,
  });

  /// Variable: tenantId
  ///
  /// Identifier of the institution on its server. It is public: it proves
  /// nothing about the host that claims it.
  final String tenantId;

  /// Variable: name
  ///
  /// Name shown to the person.
  final String name;

  /// Variable: logoUrl
  ///
  /// Address of the logo, when the institution has one.
  final String? logoUrl;

  /// Variable: themeEtag
  ///
  /// `ETag` of the theme the logo came from, to ask later whether it changed.
  final String? themeEtag;
}
