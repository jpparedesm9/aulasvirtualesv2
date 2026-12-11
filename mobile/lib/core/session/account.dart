/// File: account.dart
///
/// An institution saved on the phone, and who is signed in to it.
library;

import 'institution_brand.dart';

/// Class: AccountStatus
///
/// Whether a saved institution has a session.
enum AccountStatus { signedOut, signedIn, expired }

/// Class: Account
///
/// A saved institution. It holds no secret: it is kept in preferences, and its
/// refresh token lives apart, in the secure store.
///
/// Its `id` and `origin` never change, so a token stored under the id only ever
/// travels to the host that issued it.
class Account {
  const Account({
    required this.id,
    required this.origin,
    required this.tenantId,
    required this.institutionName,
    this.logoUrl,
    this.themeEtag,
    this.userId,
    this.userName,
    this.status = AccountStatus.signedOut,
  });

  /// Function: fromJson
  ///
  /// Reads what `toJson` wrote.
  ///
  /// Throws:
  ///
  ///    A `TypeError` when a required value is missing or has another type.
  factory Account.fromJson(Map<String, dynamic> json) => Account(
    id: json['id'] as String,
    origin: json['origin'] as String,
    tenantId: json['tenantId'] as String,
    institutionName: json['institutionName'] as String,
    logoUrl: json['logoUrl'] as String?,
    themeEtag: json['themeEtag'] as String?,
    userId: json['userId'] as String?,
    userName: json['userName'] as String?,
    status:
        AccountStatus.values.asNameMap()[json['status']] ??
        AccountStatus.signedOut,
  );

  /// Variable: id
  ///
  /// Identifier on this phone.
  final String id;

  /// Variable: origin
  ///
  /// Scheme, host and port of the institution, such as `https://inst.test`.
  final String origin;

  /// Variable: tenantId
  ///
  /// Identifier of the institution on its server.
  final String tenantId;

  /// Variable: institutionName
  ///
  /// Name of the institution.
  final String institutionName;

  /// Variable: logoUrl
  ///
  /// Address of its logo, when it has one.
  final String? logoUrl;

  /// Variable: themeEtag
  ///
  /// `ETag` of the theme the logo came from.
  final String? themeEtag;

  /// Variable: userId
  ///
  /// Who signed in; null while signed out.
  final String? userId;

  /// Variable: userName
  ///
  /// Name of that person; null while signed out.
  final String? userName;

  /// Variable: status
  ///
  /// Whether there is a session.
  final AccountStatus status;

  /// Function: host
  ///
  /// Host of the institution, as shown to the person.
  String get host => Uri.parse(origin).host;

  /// Function: copyWith
  ///
  /// A copy with the given values replaced; a null argument keeps the current
  /// value. To replace the brand as a whole, including removing the logo, use
  /// `withBrand`.
  Account copyWith({
    String? institutionName,
    String? logoUrl,
    String? themeEtag,
    String? userId,
    String? userName,
    AccountStatus? status,
  }) => Account(
    id: id,
    origin: origin,
    tenantId: tenantId,
    institutionName: institutionName ?? this.institutionName,
    logoUrl: logoUrl ?? this.logoUrl,
    themeEtag: themeEtag ?? this.themeEtag,
    userId: userId ?? this.userId,
    userName: userName ?? this.userName,
    status: status ?? this.status,
  );

  /// Function: withBrand
  ///
  /// A copy showing the name and logo of `brand`, with the same session.
  Account withBrand(InstitutionBrand brand) => Account(
    id: id,
    origin: origin,
    tenantId: tenantId,
    institutionName: brand.name,
    logoUrl: brand.logoUrl,
    themeEtag: brand.themeEtag,
    userId: userId,
    userName: userName,
    status: status,
  );

  /// Function: signedOut
  ///
  /// A copy with no session and nobody's name.
  Account signedOut() => Account(
    id: id,
    origin: origin,
    tenantId: tenantId,
    institutionName: institutionName,
    logoUrl: logoUrl,
    themeEtag: themeEtag,
  );

  /// Function: toJson
  ///
  /// The form in which it is saved.
  Map<String, dynamic> toJson() => {
    'id': id,
    'origin': origin,
    'tenantId': tenantId,
    'institutionName': institutionName,
    'logoUrl': logoUrl,
    'themeEtag': themeEtag,
    'userId': userId,
    'userName': userName,
    'status': status.name,
  };
}
