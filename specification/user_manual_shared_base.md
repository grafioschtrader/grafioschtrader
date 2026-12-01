# The gl-user-manual on the Shared Base of the gt-user-manual

**Code baseline:** backend 0.40.4, highest Flyway script `V0_40_4__gnet_library_rename.sql`; gt-user-manual commit
`7d1a7af5`, Hugo 0.167.0 extended, hugo-theme-relearn 9.5.2 (vendored in `themes/`); graflandlord commit `282c6d2`;
gl-user-manual: empty repository, remote `git@192.168.100.80:/home/git/repos/gl-user-manual.git`.

Graflandlord is built on the same reusable libraries as Grafioschtrader: `grafiosch-base`, `grafiosch-server-base`
and the Angular library `frontend/src/app/lib`, which `scripts/sync-graflandlord.mjs` mirrors into the `graflandlord`
checkout. The gt-user-manual keeps the pages that describe those libraries in `shared/`, at the paths the library help
ids open, and mounts them next to its own `content/`:

| Part of `gt-user-manual/shared/` | Content |
|---|---|
| `content/` | 16 shared pages: `intro/register`, `intro/settings`, `intro/settings/aiassistant`, `intro/userinterface`, `intro/userinterface/user_setting_ui_controls`, `intro/userrights`, `dashboard/adminwidgets`, `admindata/user`, `admindata/entitylimit`, `admindata/globalsettings`, `admindata/connectorapikey`, `admindata/taskdatachangemonitor`, `basedata/udfmetadata`, `tenantportfolio/client/managedclients`, `…/sharedaccess`, `…/sharereadaccess`. |
| `content/fragments/` | Headless fragments `dashboard-frame`, `dashboard-messages`, `messagesystem`, `proposechange`, `taskjobs-users`, included by product pages. |
| `layouts/shortcodes/` | `app`, `product`, `optref`. |
| `CLAUDE.md` | The authoring rules of the shared pages (§3). |

The gt-user-manual renders German and English and declares French as a disabled language. Graflandlord needs its own
manual, `gl-user-manual`, in German, English and French, built from its own pages plus `shared/`.

The library frontend fixes the manual paths it links to. `GlobalparameterService.toExternalHelpWebpage()` opens
`{EXTERNAL_HELP_URL}/{language}/{helpId}`, with the help ids of `lib/help/help.ids.ts`. A page describing a library
component therefore exists under the same path in every manual.

## 1. Decisions

| Topic | Decision |
|---|---|
| How gl-user-manual consumes the shared pages | Git submodule `base/` pointing at the gt-user-manual remote, pinned to a commit. gl-user-manual moves the pin when graflandlord moves to a newer library state, the same cadence `sync-graflandlord.mjs` gives the code. |
| Combining the sources | Hugo `[[module.mounts]]` of local directories; no Hugo Modules, no Go toolchain. |
| Library paths with finance wording (`tenantportfolio/client/...`) | Kept. The gl-user-manual provides section pages under those path names. |
| Publication of gl-user-manual | None for now. It is built locally with `hugo server`; GitHub Pages follows once graflandlord is far enough along. |
| GTNet pages (`admindata/gtnet/**`, `taskdescription/gtnet`) | Stay Grafioschtrader pages until graflandlord offers GTNet. |
| Installation pages (`intro/installationupdate/**`) | Stay Grafioschtrader pages. |
| Glossary | Owned by each product. `/glossar` is a path every manual provides. |
| French files of shared pages | Live next to the German and English ones in `gt-user-manual/shared/`; only the gl-user-manual renders them. |
| French UI texts | Quoted from `grafiosch-base/src/main/resources/i18n/messages_fr.properties` and, for Graflandlord's own functions, from `graflandlord-common/.../message/messages_fr.properties`. |

## 2. Layout and build of gl-user-manual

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
  urlIgnoreCheck = ['^/gl-user-manual/']
  [params.link]
    errorlevel = "error"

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

The `[markup]` block is copied from the gt-user-manual `hugo.toml`. The theme is used from the submodule, so both
manuals render with the same Relearn version; Relearn ships its own French interface texts.

A file in gl-user-manual's `content/` at the path of a shared page replaces the shared page, because the product mount
comes first. That is a transition aid only; a page that stays overridden is not shared and moves back into the product
directories of both manuals.

## 3. Authoring rules for shared pages

`gt-user-manual/shared/CLAUDE.md` holds the rules in full. Their core:

- Product name: `{{< app >}}` and `{{< app short >}}`, never inside a heading, whose anchor a shortcode would break.
- Product passages: `{{% product gl %}}…{{% /product %}}` for Markdown; `{{< product gl >}}…{{< /product >}}` for a
  passage that consists of `callout`, `youtube`, `mermaid` or `include` shortcodes, and for a passage inside a
  callout. Spaces at the edge of an inline passage stand outside it. A table row cannot be a passage.
- Links: `relref` to a shared page or to a page every manual provides; `{{% optref "/path#anchor" "text" %}}` to a page
  only some manuals have, also inside a product passage, because Hugo evaluates the shortcodes of a hidden passage.
- Anchors into fragment headings from a product page use `relref` with the anchor; Relearn's link check does not see
  the headings of an included fragment.
- Every shared page and fragment exists as `.de.md`, `.en.md` and `.fr.md` with mirrored front matter; German leads,
  and a change is carried into English and French in the same commit.
- A French file contains no `gt` passage. Where the German text keeps finance wording for Grafioschtrader — "Portfolio"
  on the client pages, the message types of `messagesystem`, the admin areas listed on `intro/userrights` — the French
  file uses the wording that fits Graflandlord.

## 4. Help-path contract

Every path a library component can open exists in every manual of a product that enables the feature:

| Help id | Path | Owner of the page |
|---|---|---|
| `HELP_DASHBOARD` | `dashboard` | product (includes `dashboard-frame`) |
| `HELP_INTRO` | `intro` | product |
| `HELP_INTRO_REGISTER` | `intro/register` | shared |
| `HELP_INTRO_NAVIGATION` | `intro/userinterface` | shared |
| `HELP_INTRO_SETTINGS` | `intro/settings` | shared |
| `HELP_INTRO_SETTINGS_AI_ASSISTANT` | `intro/settings/aiassistant` | shared |
| `HELP_INTRO_PROPOSE_CHANGE_ENTITY` | `basedata` | product (includes `proposechange`) |
| `HELP_BASEDATA_UDF_METADATA_GENERAL`, `HELP_UDF_DATA_EDIT` | `basedata/udfmetadata` | shared |
| `HELP_MESSAGE_SYSTEM` | `admindata` | product (includes `messagesystem`) |
| `HELP_GLOBAL_SETTINGS` | `admindata/globalsettings` | shared |
| `HELP_TASK_DATA_CHANGE_MONITOR` | `admindata/taskdatachangemonitor` | shared |
| `HELP_TASK_DESCRIPTION` | `admindata/taskdatachangemonitor/taskdescription` | product (includes `taskjobs-users`) |
| `HELP_TASK_DESCRIPTION_GTNET`, `HELP_GT_NET_SETUP`, `HELP_GT_NET_ADMIN_MGS`, `HELP_GT_NET_AUTOANSWER`, `HELP_GT_NET_EXCHANGE_LOG` | `admindata/gtnet/**`, `…/taskdescription/gtnet` | product (GTNet) |
| `HELP_CONNECTOR_API_KEY` | `admindata/connectorapikey` | shared |
| `HELP_USER` | `admindata/user` | shared |
| `HELP_ENTITY_LIMIT` | `admindata/entitylimit` | shared |
| `HELP_MANAGE_CLIENT` | `tenantportfolio/client/managedclients` | shared |

The language segment of the help URL is the language of the signed-in user. A French-speaking Graflandlord user opens
`/fr/<path>`, and Hugo has no fallback to another language: every path of the table except the GTNet paths needs a
French page in the gl-user-manual.

`graflandlord/frontend/src/app/shared/app.settings.ts:4` sets `HELP_URL_BASE` to the GitHub repository. Until
publication it points at the local Hugo server, `//localhost:1313/gl-user-manual`.

## 5. Work

Starts once graflandlord runs on the current library state (`sync-graflandlord.mjs`, including the help ids of
`lib/help/help.ids.ts` and the French library bundle).

1. In gl-user-manual: `git submodule add <gt-user-manual remote> base`, pinned to the commit whose `shared/` matches
   the library state of graflandlord.
2. `hugo.toml`, logo partial and theme variant as in §2.
3. GL pages in German, English and French for every product-owned path of §4 and every section page above a shared
   page: `intro`, `dashboard` (with `dashboard-frame` and `dashboard-messages`), `basedata` (with `proposechange`),
   `admindata` (with `messagesystem`), `admindata/taskdatachangemonitor/taskdescription` (with `taskjobs-users` and
   Graflandlord's own task types), `tenantportfolio`, `tenantportfolio/client`, `glossar`.
4. In gt-user-manual `shared/`: the `.fr.md` file of every shared page, of every fragment and of
   `fragments/_index`, following §3.
5. `CLAUDE.md` for gl-user-manual with the GL style rules, the French style rules and the reference to
   `base/shared/CLAUDE.md`.
6. In graflandlord, `HELP_URL_BASE` as in §4.

## 6. Acceptance

- `hugo` builds the gl-user-manual with exit code 0 under `params.link.errorlevel = "error"`, without
  `Raw HTML omitted` warnings.
- `hugo` builds the gt-user-manual unchanged: 325 DE and 326 EN pages, no `fr` directory in `public/`.
- Every path of §4 except the GTNet paths resolves to a page in German, English and French.
- Every GL page and every shared page exists in all three languages; the language switcher offers three entries.
- No rendered GL page contains "Grafioschtrader" or the abbreviation "GT" as a word outside of quoted property names.
- The help button of a library dialog in graflandlord opens the matching page of the local GL manual, in the language
  of the signed-in user.
