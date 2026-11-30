# Shared Base for the gt-user-manual and the gl-user-manual

**Code baseline:** backend 0.40.3, highest Flyway script `V0_40_4__gnet_library_rename.sql`; gt-user-manual commit
`046e9e2`, Hugo 0.167.0 extended, hugo-theme-relearn 9.5.2 (vendored in `themes/`, not a submodule).

Graflandlord is built on the same reusable libraries as Grafioschtrader: `grafiosch-base`, `grafiosch-server-base`
and the Angular library `frontend/src/app/lib`, which `scripts/sync-graflandlord.mjs` mirrors into the `graflandlord`
checkout. Everything those libraries put on screen — registration and sign-in, the settings of the menu bar, user
rights, user administration, entity limits, global settings, the background task monitor, the message system,
change proposals, additional fields, managed clients, the dashboard frame — looks and behaves the same in both
applications. The gt-user-manual documents all of it, interleaved with the finance domain. Graflandlord needs its own
manual, `gl-user-manual`, and must not maintain a second copy of those pages. Graflandlord adds French as a third
language, both in the program and in its manual, while the gt-user-manual stays German and English.

The library frontend fixes the manual paths it links to. `GlobalparameterService.toExternalHelpWebpage()`
(`lib/services/globalparameter.service.ts:216`) opens `{EXTERNAL_HELP_URL}/{language}/{helpId}`, and the help ids of
the library components are constants in `lib/help/help.ids.ts` such as `admindata/user` or
`tenantportfolio/client/managedclients`. A page describing a library component therefore has to exist under the same
path in every manual, which rules out any layout in which the shared pages move to a new place.

## 1. Decisions

| Topic | Decision |
|---|---|
| Location of the shared pages | Directory `shared/` inside the gt-user-manual repository. Grafioschtrader is the product the shared pages are written and verified against, so an edit to a shared page is one commit in the repository that is edited every day. |
| How gl-user-manual consumes them | Git submodule `base/` pointing at gt-user-manual, pinned to a commit. gl-user-manual moves the pin when graflandlord moves to a newer library state, the same cadence `sync-graflandlord.mjs` gives the code. |
| Combining the sources | Hugo `[[module.mounts]]` of local directories. No Hugo Modules, no Go toolchain, no `hugo mod`. |
| Paths of shared pages | Unchanged. A shared page keeps the path it has in the gt-user-manual today, so no URL of the published GT manual changes and no `aliases` are needed. |
| Library paths with finance wording (`tenantportfolio/client/...`) | Kept. The gl-user-manual provides section pages under those path names. |
| Publication of gl-user-manual | None for now. It is built locally with `hugo server`; GitHub Pages follows once graflandlord is far enough along. |
| GTNet pages (`admindata/gtnet/**`, `taskdescription/gtnet`) | Stay Grafioschtrader pages until graflandlord offers GTNet. They are dominated by the exchange of prices. |
| Installation pages (`intro/installationupdate/**`) | Stay Grafioschtrader pages. Image names, paths and properties are product-specific. |
| Languages | gt-user-manual: German and English. gl-user-manual: German, English and French. The French files of shared pages live next to the German and English ones in `shared/`; the GT build disables French (§2.1, §3.8). |
| Glossary | Owned by each product. `/glossar` is a path every manual provides. |
| Icons (`svg` shortcode) | Used only by Grafioschtrader pages; stays product-specific. |
| A spin-off into a repository of its own | Not planned. `git subtree split --prefix=shared` produces one with history if it is ever needed. |

## 2. Repository layout and build

### 2.1 gt-user-manual

```
gt-user-manual/
  content/              Grafioschtrader pages and every section index page
  shared/
    content/            shared pages, at their current paths
    content/fragments/  headless text blocks included by product pages (§3.3)
    layouts/shortcodes/ app.html, product.html, optref.html
    CLAUDE.md           authoring rules for shared pages (§3)
  layouts/              GT overrides: logo.html, svg.html, youtubestartend.html, refactoring-period.html, ...
  assets/ static/ svg/  GT theme variant, fonts, icons
  themes/hugo-theme-relearn/
  hugo.toml
```

`hugo.toml` gains the product parameters, a disabled French language and the mounts. Declaring a mount for a
component drops Hugo's default mount for that component, so `content` and `layouts` are declared again explicitly.
**The first mount wins** when two sources provide the same file, so the product directory is listed before the shared
one:

```toml
disableLanguages = ["fr"]

[Languages.fr]
    title = "Mode d'emploi Grafioschtrader"
    weight = 3
    label = "Français"

[params]
  product = "gt"
  appname = "Grafioschtrader"
  appshort = "GT"
  [params.link]
    errorlevel = "error"
  urlIgnoreCheck = ['^/gt-user-manual/']

[[module.mounts]]
  source = "content"
  target = "content"
[[module.mounts]]
  source = "shared/content"
  target = "content"
[[module.mounts]]
  source = "layouts"
  target = "layouts"
[[module.mounts]]
  source = "shared/layouts"
  target = "layouts"
```

The French language must be declared and disabled. A site that does not declare `fr` does not skip
`_index.fr.md`: it treats the file as a regular page of the default language and publishes it as
`/de/intro/register/_index.fr/`. With `disableLanguages = ["fr"]` Hugo ignores every French file and the GT output
contains no trace of them. The language stays declared, so enabling French for Grafioschtrader later is a matter of
removing it from `disableLanguages`.

`assets`, `static` and `archetypes` keep their default mounts. The GitHub Pages workflow
`.github/workflows/gh-pages.yml` needs no change.

`params.link.errorlevel` turns on the link check of Relearn's `render-link.html`. Links produced by `relref` arrive at
that check as absolute URLs below the base path and are reported as "not a page or a resource" although Hugo already
resolved them, hence the `urlIgnoreCheck` entry. With that entry the check reports only genuinely broken relative
links and anchors. Before it can be set to `error`, the gt-user-manual must build without these warnings, which it
produces today:

| Page (`_index.*.md`) | Problem | Fix |
|---|---|---|
| `reportportfolio/portfolios` (de, en) | `../../account/transaction/` does not exist | `relref "/transaction/account"` |
| `reportportfolio/securitycashaccountreport` (de, en) | `../../../transaction/cashaccount/` does not exist | `relref "/transaction/account"` |
| `watchlistinstrument/watchlist` (de, en) | `../../basedata/assetclass` does not exist | `relref "/basedata/instrumentbased/assetclass"` |
| `admindata/user` (de, en) | absolute link `//grafioschtrader.github.io/gt-user-manual/...` to its own site | `relref "/intro/userrights#..."` |
| `tenantportfolio/securityaccounts/transactionimport/gtpdftransform` (de) | protocol-relative external link `//www.tutego.de/...` | `https://` |
| `admindata`, `intro/installationupdate/installationafter` (en) | anchor `hauptadmin` missing in `intro/userrights/_index.en.md` | give the English heading the id `{#hauptadmin}` |
| `reportportfolio/securityaccountreport` (en) | anchor `funktionen-markierte-watchlist-ansicht` missing in the English watchlist page | explicit heading id on both languages |
| `watchlistinstrument/watchlist/dividendsplit` (de, en) | deprecated shortcode `notice` | `callout` |

A check run: `HUGO_PARAMS_LINK_ERRORLEVEL=warning hugo --destination <scratch>` lists the warnings without touching
`public/`.

### 2.2 gl-user-manual

```
gl-user-manual/
  base/          git submodule → gt-user-manual (pinned commit)
  content/       Graflandlord pages and every section index page
  layouts/       GL logo.html
  assets/        GL theme variant (assets/css/theme-graflandlord.css)
  hugo.toml
  CLAUDE.md
```

```toml
baseURL = "http://localhost:1313/gl-user-manual/"
title = "Graflandlord"
theme = "hugo-theme-relearn"
themesDir = "base/themes"
defaultContentLanguage = "de"
defaultContentLanguageInSubdir = true

[params]
  product = "gl"
  appname = "Graflandlord"
  appshort = "GL"
  themeVariant = "graflandlord"
  [params.link]
    errorlevel = "error"
  urlIgnoreCheck = ['^/gl-user-manual/']

[[module.mounts]]
  source = "content"
  target = "content"
[[module.mounts]]
  source = "base/shared/content"
  target = "content"
[[module.mounts]]
  source = "layouts"
  target = "layouts"
[[module.mounts]]
  source = "base/shared/layouts"
  target = "layouts"
```

The `[markup]` block is copied from the gt-user-manual `hugo.toml`. The languages are all enabled:

```toml
[Languages]
    [Languages.de]
        title = "Bedienungsanleitung Graflandlord"
        weight = 1
        label = "Deutsch"
    [Languages.en]
        title = "User manual Graflandlord"
        weight = 2
        label = "English"
    [Languages.fr]
        title = "Mode d'emploi Graflandlord"
        weight = 3
        label = "Français"
```

The theme is used from the submodule, so both manuals render with the same Relearn version; Relearn ships its own
French interface texts.

### 2.3 Overriding a shared page

A file in the product's `content/` at the path of a shared page replaces the shared page, because the product mount
comes first. This is the escape hatch for a page that has to diverge during a transition. A page that stays
overridden in one product is not shared: it moves back into the product directories of both manuals.

## 3. Authoring rules for shared pages

These rules go into `shared/CLAUDE.md` (German, like the existing `CLAUDE.md` of the gt-user-manual) and are
referenced from the gt-user-manual `CLAUDE.md`. The existing style rules of that file — Swiss spelling, UI texts from
the resource bundles, front matter `date` = today minus one day, titles never changed — apply unchanged.

### 3.1 Product name

The text of the shared candidates names the product constantly, mostly as "GT". A shared page writes
`{{< app >}}` for the full name (`params.appname`) and `{{< app short >}}` for the abbreviation (`params.appshort`).

`shared/layouts/shortcodes/app.html`:

```go-html-template
{{- if eq (.Get 0) "short" }}{{ site.Params.appshort }}{{ else }}{{ site.Params.appname }}{{ end -}}
```

The shortcode also works inside a `mermaid` block, for example `participant GT as {{< app >}}` in `managedclients`.

### 3.2 Product-specific passages

`{{% product gt %}}…{{% /product %}}` renders its content only in the manual whose `params.product` matches. Several
products are given as one quoted, comma-separated argument (`{{% product "gt,gl" %}}`); Hugo rejects an unquoted
comma in a shortcode argument.

`shared/layouts/shortcodes/product.html`:

```go-html-template
{{- if in (split (.Get 0) ",") site.Params.product }}{{ .Inner }}{{ end -}}
```

Used with `{{% %}}` so that the inner Markdown, including `relref` and nested shortcodes, is rendered with the page.
YouTube videos show the Grafioschtrader interface and are always wrapped in `{{% product gt %}}`.

A page whose product-specific passages reach about a third of its text is not a shared page with variants. It is
split: the generic part becomes a shared page or a fragment, and the product-specific part becomes a product page.

### 3.3 Fragments

A product-owned page that contains a library topic among product topics includes the library topic from a headless
fragment:

```markdown
{{< include "/fragments/taskjobs-users" >}}
```

A fragment is a leaf bundle `shared/content/fragments/<name>/index.de.md` (and `index.en.md`) with
`headless: true`. `shared/content/fragments/_index.de.md` and `_index.en.md` carry
`build: { render: never, list: never }`, so the section produces no page and no menu entry. Relearn's `include`
resolves the path as a page first and inserts its rendered content. Heading ids such as `{#JOB15}` survive, so
anchors pointing into the including page keep working. The angle-bracket form `{{< include >}}` is required: the
percent form passes the already rendered HTML through Goldmark again, which drops it because `unsafe` is off.

### 3.4 Links

- A shared page or fragment links to another shared page with `relref` only. A missing target is `REF_NOT_FOUND`
  and fails the build, so the GL build catches every link that would only resolve in the GT manual.
- A shared page links to a page that exists in only some manuals with
  `{{< optref "/admindata/taxdata" "Steuerdaten" >}}`: a link where the page exists, the plain text elsewhere.

  `shared/layouts/shortcodes/optref.html`:

  ```go-html-template
  {{- with site.GetPage (.Get 0) }}<a href="{{ .RelPermalink }}">{{ $.Get 1 }}</a>{{ else }}{{ .Get 1 }}{{ end -}}
  ```
- Relative Markdown links (`](../...)`) are not used on shared pages. Moving a page converts them to `relref`.
- An anchor link from a shared page targets a heading of a shared page, or a heading id that every product page
  under that path defines (`/glossar` is such a path; `#JOBnn` anchors of `taskdescription` are such ids for library
  task types).

### 3.5 Texts from the application

UI texts quoted on a shared page come from the library bundles
`backend/grafiosch-base/src/main/resources/i18n/messages*.properties`. A text that only exists in
`backend/grafioschtrader-common/src/main/resources/message/messages*.properties` belongs in a `product gt` passage.
Property names are quoted with the library prefix, for example `g.main.user.admin.mail`; the legacy `gt.` names that
`LegacyGtPropertyEnvironmentPostProcessor` still maps are mentioned only in GT passages.

### 3.6 Front matter and menu order

The top-level section pages (`intro`, `dashboard`, `basedata`, `admindata`, `tenantportfolio`, `glossar` and every
other direct child of the content root) are always owned by the product, never shared. They introduce the product
and order its menu. A shared page may have children of its own, shared or product-owned. A shared page keeps its current `weight`; a product places its own
pages around those values. Both language files of a shared page move together and keep mirrored front matter.

### 3.7 Icons

Shared pages use no `svg` shortcode. The GT shortcode reads its file with `readFile "svg/…"`, which resolves against
the project directory, ignores mounts and returns an empty string without an error when the file is missing. Should a
shared page ever need an icon, the shortcode is reimplemented on `resources.Get` from an `assets/svg` mount, which
fails visibly.

### 3.8 Languages

Every shared page and every fragment exists as `.de.md`, `.en.md` and `.fr.md` with mirrored front matter. German
leads, as in the rest of the gt-user-manual: a change to the German text is carried into the English and the French
file in the same commit. Only the gl-user-manual renders the French file, so the French text is checked with a GL
build (`hugo server` in gl-user-manual after moving the submodule to the working copy, or with `base/` replaced by a
local checkout).

French UI texts quoted on a shared page come from `messages_fr.properties` of the library
(`backend/grafiosch-base/src/main/resources/i18n/`); texts of Graflandlord's own functions come from the bundle of
`graflandlord-common`. Property names, help paths and heading ids are identical in all three languages. A heading id
an anchor relies on (`{#JOBnn}`, `{#hauptadmin}`) is written explicitly in each language rather than derived from the
translated heading.

Product passages (§3.2) inside a French file only ever use `gl`, because no other product renders it; GT passages are
left out of the French file instead of being translated.

## 4. Help-path contract

Every path a library component can open must exist in every manual of a product that enables the feature. The
paths in `lib/help/help.ids.ts`:

| Help id | Path | Owner of the page |
|---|---|---|
| `HELP_DASHBOARD` | `dashboard` | product (§5) |
| `HELP_INTRO` | `intro` | product |
| `HELP_INTRO_REGISTER` | `intro/register` | shared |
| `HELP_INTRO_NAVIGATION` | `intro/userinterface` | shared |
| `HELP_INTRO_SETTINGS` | `intro/settings` | shared |
| `HELP_INTRO_SETTINGS_AI_ASSISTANT` | `intro/settings/aiassistant` | shared |
| `HELP_INTRO_PROPOSE_CHANGE_ENTITY` | `basedata` | product |
| `HELP_BASEDATA_UDF_METADATA_GENERAL` | `basedata/udfmetadata` | shared |
| `HELP_MESSAGE_SYSTEM` | `admindata` | product |
| `HELP_GLOBAL_SETTINGS` | `admindata/globalsettings` | shared |
| `HELP_TASK_DATA_CHANGE_MONITOR` | `admindata/taskdatachangemonitor` | shared |
| `HELP_TASK_DESCRIPTION` | `admindata/taskdatachangemonitor/taskdescription` | product |
| `HELP_TASK_DESCRIPTION_GTNET` | `admindata/taskdatachangemonitor/taskdescription/gtnet` | product (GTNet) |
| `HELP_CONNECTOR_API_KEY` | `admindata/connectorapikey` | shared |
| `HELP_USER` | `admindata/user` | shared |
| `HELP_ENTITY_LIMIT` | `admindata/entitylimit` | shared |
| `HELP_MANAGE_CLIENT` | `tenantportfolio/client/managedclients` | shared |

The language segment of the help URL is the language of the signed-in user (`gps.getUserLang()`). A French-speaking
Graflandlord user therefore opens `/fr/<path>`, and Hugo has no fallback to another language: every path of the table
needs a French page in the gl-user-manual, or the help button leads to a 404.

Library components also use help ids that only the Grafioschtrader application registers in
`shared/help/help.ids.ts` (`AppHelpIds`). In graflandlord these keys are `undefined` and the help button does nothing:

| Library component | Key used | Value registered by GT |
|---|---|---|
| `gnet.setup.table`, `gnet-edit`, `gnet-config-edit`, `gnet-config-entity-edit`, `gnet-message-edit`, `gnet-message-treetable` | `HELP_GT_NET_SETUP` | `admindata/gtnet/setup` |
| `gnet-admin-messages` | `HELP_GT_NET_ADMIN_MGS` | `admindata/gtnet/setup/msgadmin` |
| `gnet-message-answer-edit`, `gnet-message-answer-table` | `HELP_GT_NET_AUTOANSWER` | `admindata/gtnet/autoanswer` |
| `gnet-exchange-log` | `HELP_GT_NET_EXCHANGE_LOG` | `admindata/gtnet/exchangelog` |
| `udf-general-edit` | `HELP_WATCHLIST_UDF` | `watchlistinstrument/watchlist/udf` |

These keys move into the library `HelpIds` object with the same values, and the four GTNet entries are removed from
`AppHelpIds`. `udf-general-edit` switches to a new library key `HELP_UDF_DATA_EDIT` with the default
`basedata/udfmetadata`; Grafioschtrader registers `HELP_UDF_DATA_EDIT: 'watchlistinstrument/watchlist/udf'` in
`AppHelpIds`, which `registerHelpIds()` (`Object.assign`) lays over the default. Afterwards no file under
`frontend/src/app/lib` references a help key that `lib/help/help.ids.ts` does not define.

graflandlord itself has two faults in its help setup:

- `graflandlord/frontend/src/app/app.component.ts:115` writes `EXTERNAL_HELP_URL` into `sessionStorage`, while the
  library reads it from `localStorage`. It must use `localStorage`, as `grafioschtrader/frontend/src/app/app.component.ts:73`
  does.
- `graflandlord/frontend/src/app/shared/app.settings.ts:4` sets `HELP_URL_BASE` to the GitHub repository. Until
  publication it points at the local Hugo server, `//localhost:1313/gl-user-manual`.

## 5. Page triage

Classes: **S** shared as is (only §3.1 and link conversion), **SV** shared with `product` passages, **F** product page
that includes shared fragments, **P** product page. Every page listed below exists in German and English; both move
together. The French files of the S and SV pages and of the fragments are added in stage 2.

| Path | Class | Content that decides it |
|---|---|---|
| `intro` | P | Why the product exists and who it is for. |
| `intro/register` | S | Registration, sign-in, passkeys, second factor, password reset. The video and the link to `intro/installationupdate/installationbefore` become a GT passage and an `optref`. |
| `intro/settings` | SV | Password, sign-in security, nickname and locale, appearance, export and deletion are library. GT passages: language-model keys (`gt.ai.*`), the list of exported data, the links to `algoalert/**`, the child `historicalpriceload`. The video is GT. |
| `intro/settings/aiassistant` | SV | Personal access tokens and OAuth applications are library; what an assistant may read (portfolios, dividends, period performance) is a GT passage. |
| `intro/settings/historicalpriceload` | P | Price connectors. |
| `intro/userinterface` | SV | Layout, dialogs, YAML editor and date handling are library. The list of YAML-edited settings and the date examples (transfer, corporate action, historical price) become GT passages; the video is GT. |
| `intro/userinterface/user_setting_ui_controls` | S | Table, tree, column visibility, compact display, charts. The dividend example link becomes `optref`. |
| `intro/userrights` | SV | Private and shared data, roles, optimistic locking. The list of admin-only views links mostly to GT pages and uses `optref`; the video is GT; the property is `g.main.user.admin.mail`. |
| `intro/history_of_gt`, `intro/installationupdate/**` | P | Product history and installation. |
| `dashboard` | F | Top-level section. "Aufbau der Ansicht", "Anordnung bearbeiten" and "Aktualisieren" come from a fragment; "Welche Widgets Sie sehen" is product-specific. |
| `dashboard/widgets` | F | GT widgets; "Ungelesene Nachrichten" and "Offene Datenänderungsanträge" come from fragments. |
| `dashboard/adminwidgets` | S | Requests for limit changes. |
| `admindata` | F | Section index of the product; the message-system part comes from a fragment. |
| `admindata/user` | S | User table, editing, limits per user, owner change, second factor removal, change proposals. The example entities "Wertpapier, Watchlist, Konto" are made neutral. |
| `admindata/entitylimit` | SV | Kinds and scope of limits are library; "Welche Limiten sind vorgegeben" lists GT entities and is a GT passage. |
| `admindata/globalsettings` | SV | Editing, password rule, input-rule validation are library; language models, tenant keys and MCP (`gt.ai.*`) are GT passages. |
| `admindata/connectorapikey` | SV | The dialog is library; the data sources and subscription types are GT passages. |
| `admindata/taskdatachangemonitor` | SV | Queues, table, creating, deleting, interrupting are library; examples naming split, dividend and job 30 become GT passages; the video is GT. |
| `admindata/taskdatachangemonitor/taskdescription` | F | Product page in every manual, because each product has its own task types. The library task groups ("Benutzer und Nachrichten" with jobs 15, 16, 29 and every other library task type) come from fragments; their `{#JOBnn}` ids stay. |
| `…/taskdescription/gtnet`, `…/pricedata`, `…/splitdividend` | P | GT task types. |
| `admindata/gtnet/**`, `taxdata`, `tradingcalendar`, `historyquotequality` | P | GT functions. |
| `basedata` | F | Section index of the product; "Datenänderungswunsch" comes from a fragment, "Abgeleitetes Instrument" stays GT. |
| `basedata/udfmetadata` | SV | Defining, sharing and adopting additional fields is library; the information objects (currency pairs, instruments), the website-URL example and the video are GT passages. |
| `basedata/udfmetadata/instruments` | P | Instrument fields. |
| `tenantportfolio/client` | P | The client dialog has finance properties. |
| `tenantportfolio/client/managedclients`, `sharedaccess`, `sharereadaccess` | SV | Managed clients and read sharing are library. "Portfolio" as the name of a client's data becomes `{{< app >}}`-neutral wording or a GT passage. |
| `glossar` | P | Required path in every manual (§3.4). |

Which job numbers are library task types is decided from the backend: a task type defined in
`grafiosch-base/.../grafiosch/types/TaskTypeBase.java` is library, one defined only in
`grafioschtrader-common/.../grafioschtrader/types/TaskTypeExtended.java` is GT.

## 6. Stage 1 — restructure gt-user-manual

Work in the gt-user-manual repository, plus the library help keys in grafioschtrader:

1. Add `shared/layouts/shortcodes/{app,product,optref}.html`, the product parameters, the disabled French language
   and the mounts (§2.1).
2. Move the pages classified S and SV in §5 from `content/` to `shared/content/` with `git mv`, keeping paths. Apply
   §3.1, §3.2 and §3.4 to them.
3. Create the fragments for the F pages and replace the moved passages by `{{< include >}}`.
4. Fix the links listed in §2.1 and set `params.link.errorlevel = "error"`.
5. Write `shared/CLAUDE.md` and add a section "Gemeinsame Basis" to the gt-user-manual `CLAUDE.md` and `AGENTS.md`
   that names `shared/`, the class of a page and §3 as the rules. Extend the `update-user-manual` skill
   (`.agents/skills/update-user-manual/SKILL.md`) with the decision where a new or changed page belongs: library
   component (`frontend/src/app/lib`, `grafiosch-*`) → `shared/`, otherwise `content/`.
6. In grafioschtrader, move the help keys into `lib/help/help.ids.ts` (§4).

Acceptance:

- `hugo` builds the gt-user-manual with exit code 0 and no link warnings.
- The rendered text of every GT page is unchanged. Build the commit before and after into two scratch directories,
  extract the text content of each page's article element, and compare per page; only whitespace may differ.
- The page count per language (323 DE, 324 EN at the baseline) is unchanged, `fragments` produces no page, and
  `public/` contains no `fr` directory and no path ending in `.fr`.
- `grep -rn "\](\.\./" shared/content` finds nothing.
- `frontend/src/app/lib` references only help keys defined in `lib/help/help.ids.ts`; `npm run build` passes.

## 7. Stage 2 — set up gl-user-manual

Starts once graflandlord runs on the current library state.

1. `git init` in `gl-user-manual`, `git submodule add <gt-user-manual remote> base`, pinned to the commit whose
   `shared/` matches the library state of graflandlord.
2. `hugo.toml`, logo partial and theme variant as in §2.2.
3. GL section index pages for every path in §4 whose page is product-owned or whose parent section is
   product-owned: `intro`, `dashboard`, `basedata`, `admindata`, `admindata/taskdatachangemonitor/taskdescription`
   (with the library fragments), `tenantportfolio`, `tenantportfolio/client`, plus `glossar`.
4. French files for every S and SV page and every fragment, written in gt-user-manual `shared/` (§3.8), and the GL
   pages of item 3 in German, English and French.
5. `CLAUDE.md` for gl-user-manual with the GL style rules, the French style rules, and the reference to
   `base/shared/CLAUDE.md`.
6. In graflandlord, the two help-setup corrections of §4.

French in the manual depends on French in the program: the manual quotes the French UI texts, and a French help link
only arises when a user can choose French. Opening the libraries to a configurable language set and adding
`messages_fr.properties` is specified in `specification/library_configurable_languages.md`. Until its French library
bundle exists, the French files of item 4 are written against the German text and their UI texts are checked
afterwards.

Acceptance:

- `hugo` builds the gl-user-manual with exit code 0 under `params.link.errorlevel = "error"`.
- Every path of §4 except the GTNet paths resolves to a page in German, English and French.
- Every GL page and every shared page exists in all three languages; the language switcher offers three entries.
- No rendered GL page contains "Grafioschtrader" or the abbreviation "GT" as a word outside of quoted property names.
- The help button of a library dialog in graflandlord opens the matching page of the local GL manual.
