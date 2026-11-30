# Configurable User Interface Languages in the Grafiosch Libraries

**Code baseline:** backend 0.40.3, highest Flyway script `V0_40_4__gnet_library_rename.sql`.

Graflandlord offers German, English and French. Grafioschtrader stays German and English. Both run on the same
libraries — `grafiosch-base`, `grafiosch-server-base` and `frontend/src/app/lib` — which `scripts/sync-graflandlord.mjs`
copies from this repository into the graflandlord checkout. The libraries fix the language set to German and English
in code, so a third language cannot be switched on by an application. This specification turns the language set into
a per-application setting and adds French to the library bundle.

The library texts in French are maintained in this repository, in `grafiosch-base`, next to German and English. From
then on every library text is written in three languages in the same commit, even though Grafioschtrader does not
offer French.

## 1. Where the language set is fixed today

| Place | What it does |
|---|---|
| `grafiosch-base/.../grafiosch/BaseConstants.java:160` | `G_LANGUAGE_CODES = Arrays.asList("de", "en")`. |
| `GlobalparametersJpaRepositoryImpl.getSupportedLocales()` (`grafiosch-server-base`) | Offers every JVM locale whose language is in `G_LANGUAGE_CODES` as the user's locale; this list feeds the locale selection of registration and settings. |
| `GlobalparametersJpaRepositoryImpl.getPasswordRegexProperties()` | Creates the default password rule with one hint text per code of `G_LANGUAGE_CODES`. |
| `PasswordRegexProperties.checkForValid()` (`grafiosch-base`) | Rejects a password rule that lacks a hint text for a code of `G_LANGUAGE_CODES`; called from the entity `Globalparameters`. |
| `ValidMultilanguageValidator` (`grafioschtrader-common`) | Requires a `MultilanguageString` to hold exactly two non-blank entries of `G_LANGUAGE_CODES`. |
| `PerformanceReportPdfService`, `PerformanceReportValidation`, `SecurityChartPdfService` (`grafioschtrader-server`), `PerformanceReportSettings` (`grafioschtrader-common`) | Offer and validate the report language against `G_LANGUAGE_CODES`. |
| `AppHelper.getNonUserDefinedLanguage()` (`frontend/src/app/lib/helper/app.helper.ts:51`) | Reduces the browser language to `de` or `en` before sign-in; used by the app initializer, the login, the login service and the logout dialog. |
| `LocaleFormat.getTimeLocale()` (`frontend/src/app/lib/helper/locale.format.ts:155`) | Maps the user locale to a moment locale out of `de`, `de-ch`, `en-gb`, `en-au`, `en-nz`, `en`; only those moment locales are imported. |
| `NlsPayloadService.toSupportedLanguage()` (`grafiosch-server-base`) | Reduces the language tag of the public text endpoint to a code of `G_LANGUAGE_CODES`, English otherwise. |
| `NlsBundleGuard.checkBundlePair()` (`grafiosch-base/.../nls/NlsBundleGuard.java:44`) | Checks `messages.properties` against `messages_de.properties` only. |
| `NlsBaseBundleGuardTest.baseKeysMapUniquely()` | Validates the key nesting for the languages `null` and `de` only. |

The classes that resolve a text for a user — `SendMailInternalExternalService`, `StatelessLoginFilter`,
`UserAdminResource`, `EntityLimitResource`, `ProposeUserTaskJpaRepositoryImpl`, `RestHelper` —
already work with `Locale.forLanguageTag(user.getLocaleStr())` and pick up a French bundle without change. `Language`
(`grafiosch-base/.../types/Language.java`) already contains `FRENCH`. `ReleaseNoteResource` already falls back to
English for a language without release notes. `GNetProtocolStartupValidator` requires English and German as the
languages of the GTNet protocol between instances; that is a property of the protocol, not of the user interface, and
stays as it is.

## 2. Decisions

| Topic | Decision |
|---|---|
| Source of the language set | Spring property `g.languages`, a comma-separated list of ISO 639-1 codes. Default `de,en` in `grafiosch-server-base/src/main/resources/grafiosch-application.properties`; graflandlord sets `g.languages=de,en,fr`. It is a property and not a global parameter, because the set is bound to the bundles shipped in the build and must not be edited at runtime. |
| English | Mandatory member of every set. `messages.properties` is English, it is the fallback of the message source (`setDefaultLocale(Locale.US)`) and the fallback of the frontend. |
| Access from code without Spring | `grafiosch-base` gets a holder `grafiosch.common.UiLanguages` with static `codes()` and `isSupported(String)`. It is initialized once from `g.languages` at context start and returns `de,en` while uninitialized, so plain unit tests behave as today. `BaseConstants.G_LANGUAGE_CODES` is removed; every user listed in §1 reads `UiLanguages.codes()`. |
| Frontend | Reads the set from a new public endpoint before it chooses a language; no language list in TypeScript. |
| French library texts | `grafiosch-base/src/main/resources/i18n/messages_fr.properties`, maintained in this repository. |
| French apostrophe | Typographic `’` (U+2019) in every French value. It needs no escaping in `MessageFormat`, unlike `'`. |
| Grafioschtrader | Keeps `de,en` by inheriting the default; its observable behaviour does not change (§6). |

## 3. Backend

### 3.1 Property, holder and startup check

`grafiosch-application.properties`:

```properties
# User interface languages of the application (ISO 639-1, comma-separated, must contain en).
# Every code other than en needs i18n/messages_<code>.properties on the class path.
g.languages=de,en
```

`grafiosch.common.UiLanguages` (`grafiosch-base`): immutable list, `codes()`, `isSupported(String code)` comparing
case-insensitively on the language part (`fr-CH` → `fr`), and a package-visible `initialize(List<String>)` that may
run once.

`grafiosch.config.UiLanguagesConfiguration` (`grafiosch-server-base`) reads `g.languages` and calls
`UiLanguages.initialize()` in a `@PostConstruct`. The context start fails when

- `en` is missing,
- a code is not a constant of `Language`,
- a code other than `en` has no `i18n/messages_<code>.properties` on the class path.

The test contexts of both applications run with the default and therefore with `de,en`.

### 3.2 Users of the former constant

- `getSupportedLocales()` filters on `UiLanguages.isSupported(loc.getLanguage())`. With `fr` this adds `fr`, `fr-CH`,
  `fr-FR`, `fr-BE`, `fr-CA`, `fr-LU` and the other JVM locales of at most five characters.
- `getPasswordRegexProperties()` builds the default hint texts over `UiLanguages.codes()`;
  `messages_fr.properties` carries `g.password.regex.default`.
- `PasswordRegexProperties.checkForValid()` requires a hint for every code of `UiLanguages.codes()`. A rule stored
  before a language was added lacks that hint; the administrator's next save has to supply it. Until then the
  frontend shows the English hint (§4.3).
- `ValidMultilanguageValidator`: the map holds exactly `UiLanguages.codes().size()` non-blank entries, all of them
  supported codes. In Grafioschtrader that remains two entries, German and English.
- The PDF report services of Grafioschtrader offer and validate `UiLanguages.codes()`.

### 3.3 Public language endpoint and the text endpoint

`GlobalparametersResource` gets `GET /api/globalparameters/languages`, returning `UiLanguages.codes()` as a JSON
array, for example `["de","en"]`. `SecurityConfig.configureGlobalParameters()` adds it to the `permitAll` GET
matchers next to `/locales` and `/properties/*`.

`NlsPayloadService.toSupportedLanguage()` reduces the requested tag to its language and answers every language
outside `BaseConstants.G_LANGUAGE_CODES` with English; the memo `payloadByLanguage` is keyed by that reduced
language, so the public endpoint cannot grow it with invented tags. The method switches from
`G_LANGUAGE_CODES.contains()` to `UiLanguages.isSupported()`; the English fallback stays, because a `404` would stop
the frontend bootstrap in `showNlsBootstrapFailure()`.

### 3.4 Application bundles in front of the library bundle

An application lists its own bundle before the library bundle (`grafioschtrader-server/.../config/MessageConfig.java:34`).
`ReloadableResourceBundleMessageSource` merges every file of the first basename — including its language-neutral
`messages.properties` — over every file of the second one. A key that the application relabels in its
`messages.properties` but not in its `messages_fr.properties` therefore shows the application's English text to a
French user, even though the library has a French one. An application that offers French keeps its own bundle
complete in French; the generalized guard of §5 enforces it.

## 4. Frontend library

### 4.1 Language set at bootstrap

`GlobalparameterService` gets `loadUiLanguages(): Observable<string[]>` for the new endpoint, and the lib exports a
bootstrap helper `initUiLanguage(translateService, gps): Promise<void>` that

1. loads the set and keeps it in `sessionStorage` under the new key `GlobalSessionNames.UI_LANGUAGES`,
2. picks the language from `sessionStorage` (`GlobalSessionNames.LANGUAGE`) or the browser language,
3. reduces it with `AppHelper.getNonUserDefinedLanguage(lang, uiLanguages)`,
4. calls `translateService.use()`.

The NLS initializers in `frontend/src/app/app.config.ts:109` and in the library host
`frontend/src/grafiosch-host/main.ts:277` call this helper instead of their own language choice, keeping the existing
failure handling. graflandlord's initializer calls the same helper. The mobile host `frontend/src/gt-mobile` belongs
to Grafioschtrader alone, chooses its language with `mobileBootstrapLanguage()` and stays as it is.

`AppHelper.getNonUserDefinedLanguage(currentLang, uiLanguages = ['de', 'en'])` returns `currentLang` when the set
contains it and `en` otherwise. The callers in `login.component.ts`, `log-in.service.ts` and
`logout-release-request-dynamic-dialog.component.ts` pass the set from `sessionStorage`.

### 4.2 Dates

`locale.format.ts` additionally imports `moment/locale/fr.js` and `moment/locale/fr-ch.js`. `getTimeLocale()` returns
the lower-cased locale when `moment.locales()` contains it, else its language part when contained, else `en`. For
`de`, `de-ch`, `en-gb`, `en-au`, `en-nz` and `en` this yields the same results as today.

### 4.3 Password hint

`password.base.component.ts:67` and `password-reset.component.ts:88` read
`languageErrorMsgMap[userLang] ?? languageErrorMsgMap['en'] ?? ''`.

### 4.4 Optimus UI texts

`log-in.service.ts:37` passes the `optimus` texts of the current language to `optimusConfig.setTranslation()`. They are
library keys, so `messages_fr.properties` contains the complete `optimus` group; no further change is needed.

## 5. Bundles and guards

`grafiosch-base/src/main/resources/i18n/messages_fr.properties` holds all 891 keys of the library
`messages.properties`, UTF-8 without BOM. Keys are never added to a German or English file alone: a new or changed
library key carries its German and French value in the same commit.

`NlsBundleGuard` is generalized from a pair to a bundle with any number of translations:

```java
public static List<String> checkBundle(String bundleBaseName, Map<String, Set<String>> enReuseByLanguage)
```

The map holds one entry per translation language with its allowlist of values deliberately equal to English. For
every language it runs the existing checks — duplicates, key charset, two-way parity with `messages.properties`,
EN reuse, placeholder dialect including the doubled-quote rule for `MessageFormat` values — and reads the file with
the strict UTF-8 decoder. `checkBundlePair()` disappears.

| Caller | Bundle | Languages |
|---|---|---|
| `NlsBaseBundleGuardTest` (`grafiosch-base`) | `i18n/messages` | `de` → `i18n/nls-en-reuse.txt`, `fr` → `i18n/nls-en-reuse-fr.txt` |
| `NlsBundleGuardTest` (`grafioschtrader-server`) | `i18n/messages` | `de`, `fr` as above |
| `NlsBundleGuardTest` (`grafioschtrader-server`) | `message/messages` | `de` → `message/nls-en-reuse.txt` |

`NlsBaseBundleGuardTest.baseKeysMapUniquely()` iterates over `null`, `de` and `fr`.

An application that offers French calls `checkBundle()` for its own bundle with `fr` included; graflandlord does so
for the bundle of `graflandlord-common`.

Documentation that names the bundle files is extended to the fifth file: the section "Message Properties Encoding" of
`CLAUDE.md` and the NLS section of `backend/CLAUDE.md`, which also gains the rule that a library key is written in
English, German and French in the same commit, with `’` as the French apostrophe.

## 6. Acceptance for Grafioschtrader

Grafioschtrader inherits `g.languages=de,en` and does not change behaviour:

- `GET /api/globalparameters/locales` returns the same list as before the change.
- `GET /api/globalparameters/languages` returns `["de","en"]`.
- `GET /api/globalparameters/properties/de` and `/en` return byte-identical documents with the same `ETag` as before
  the change; `/properties/fr` returns the English document.
- The language options and validation of the PDF reports, the asset class sub-category validation and the password
  rule behave as before.
- Before sign-in a browser set to French shows the English interface, as before.
- `mvn clean install -DskipTests` ends without compiler warnings, `NlsBaseBundleGuardTest` and `NlsBundleGuardTest`
  pass, `npm run build` and `npm test` pass.

## 7. Stages

**Stage 1 — mechanism.** §3, §4 and the generalized guard of §5, with `fr` not yet in the callers' language maps. No
French file exists yet; Grafioschtrader is verified against §6.

**Stage 2 — French library bundle.** `messages_fr.properties` with all library keys, `nls-en-reuse-fr.txt`, `fr` in
the guard callers and in `baseKeysMapUniquely()`, and the documentation of §5. Verification in the library host
`grafiosch-test-integration` (port 8081, `npm run start:grafiosch`) with `g.languages=de,en,fr` set for that run:
registration, sign-in, settings, user administration, global settings and the task monitor in French, the locale
selection offering French locales, and dates formatted with the French moment locale.

graflandlord takes both stages over through `sync-graflandlord.mjs` and then sets `g.languages=de,en,fr`, calls
`initUiLanguage()` in its initializer and guards its own bundle with `fr`.
