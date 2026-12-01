# French User Interface in Graflandlord

**Code baseline:** backend 0.40.4, highest Flyway script `V0_40_4__gnet_library_rename.sql`; graflandlord commit
`282c6d2` (libraries of Grafiosch 0.40.3).

Graflandlord offers German, English and French; Grafioschtrader stays German and English. Both run on the same
libraries — `grafiosch-base`, `grafiosch-server-base` and `frontend/src/app/lib` — which `scripts/sync-graflandlord.mjs`
copies from this repository into the graflandlord checkout. The libraries take their language set from the Spring
property `g.languages` and ship French texts:

| Library part | What it provides |
|---|---|
| `grafiosch-application.properties` (`grafiosch-server-base`) | `g.languages=de,en`, the default every application inherits. |
| `grafiosch.common.UiLanguages` (`grafiosch-base`) | The set for code without Spring: `codes()`, `isSupported(String)`. |
| `grafiosch.config.UiLanguagesConfiguration` (`grafiosch-server-base`) | Reads `g.languages` at context start; fails without `en`, with an unknown code, or with a code whose `i18n/messages_<code>.properties` is missing. |
| `GET /api/globalparameters/languages` | The set as a JSON array, public. |
| `i18n/messages_fr.properties`, `i18n/nls-en-reuse-fr.txt` (`grafiosch-base`) | All library texts in French and the allowlist of values deliberately equal to English. |
| `NlsBundleGuard.checkBundle(bundleBaseName, enReuseByLanguage)` | Parity, encoding, key and placeholder checks for any number of translations. |
| `initUiLanguage(translateService, gps)` (`lib/translator/ui-language.initializer.ts`) | Loads the set, keeps it in `sessionStorage` (`GlobalSessionNames.UI_LANGUAGES`), chooses the language and loads its texts. |
| `OPTIMUS_TRANSLATIONS.fr` (`lib/translator/optimus.translations.ts`) | French texts of the Optimus UI widgets. |

What is left is the adoption in the graflandlord checkout.

## 1. Library state

`node scripts/sync-graflandlord.mjs` brings the libraries of this repository into graflandlord. graflandlord builds
on that state before any of the following steps; `grafiosch.version` in `graflandlord/backend/pom.xml` follows the
version of this repository.

## 2. Backend

- `graflandlord-server/src/main/resources/application.properties` sets `g.languages=de,en,fr`. The test contexts keep
  the library default `de,en`.
- `graflandlord-common/src/main/resources/message/messages_fr.properties` holds every key of the application's
  `messages.properties`, UTF-8 without BOM, with the typographic `’` as apostrophe. The application bundle is listed
  before the library bundle (`graflandlord/config/MessageConfig.java:23`), and `ReloadableResourceBundleMessageSource`
  merges every file of the first basename — including its language-neutral `messages.properties` — over the second
  one. A key the application relabels in `messages.properties` but not in `messages_fr.properties` would therefore
  show its English text to a French user although the library has a French one.
- `graflandlord-common/src/main/resources/message/nls-en-reuse.txt` and `nls-en-reuse-fr.txt` hold the keys whose
  German or French value deliberately equals the English one.
- A guard test `graflandlord.nls.NlsBundleGuardTest` in `graflandlord-server`, modelled on the one of
  Grafioschtrader, calls `NlsBundleGuard.checkBundle()` for `i18n/messages` with `de` and `fr` and for
  `message/messages` with `de` and `fr`.

## 3. Frontend

The NLS initializer in `graflandlord/frontend/src/app/app.config.ts:99` replaces its own language choice
(`AppHelper.getNonUserDefinedLanguage(sessionStorage.getItem(...) ?? translateService.getBrowserLang())`) by
`initUiLanguage(inject(TranslateService), inject(GlobalparameterService))` and keeps its failure handling
(`showNlsBootstrapFailure()` and the never-resolving promise).

## 4. Acceptance

- The graflandlord backend starts with `g.languages=de,en,fr`; `GET /api/globalparameters/languages` returns
  `["de","en","fr"]`, `/locales` offers the French locales, `/properties/fr` returns the French document.
- The guard test of §2 passes; `mvn clean install -DskipTests` ends without compiler warnings; the frontend build
  passes.
- In a browser set to French, the login screen, registration, sign-in, settings, user administration, global
  settings and the task monitor are French, and dates use the French moment locale (`fr`, `fr-ch`).
- A password rule stored before French was added has no French hint; the frontend shows the English one until the
  administrator saves the rule with a French hint.
