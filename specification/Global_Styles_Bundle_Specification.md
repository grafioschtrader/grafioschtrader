# Frontend Global Styles Without Bootstrap and Font Awesome — Specification

**Code baseline:** backend 0.40.6, highest Flyway script `V0_40_6__task_daily_claim.sql`; frontend with
`bootstrap` 5.3.9, `font-awesome` 4.7.0, `flag-icons` 6.15.0, `@openng/icons` 1.0.0, `normalize.css` 8.0.1.

The global stylesheet bundle of the `frontend` project (`dist/browser/styles-*.css`) is 320 KB raw, 52 KB gzip, and
blocks the first render. Two inputs make up most of it and are used only in a small part:

| Input | Raw | Gzip | Use |
|---|---|---|---|
| `bootstrap/dist/css/bootstrap.min.css` | 232 KB | 31 KB | Reboot, about 90 classes (§3.1) and the dark scheme switch (§3.2) |
| `font-awesome/css/font-awesome.min.css` | 31 KB | 7 KB | 31 icons and four modifiers (§3.3), plus a 77 KB `woff2` font on first use |
| `flag-icons/css/flag-icons.min.css` | 28 KB | 2.4 KB | Country flags, built from country codes at run time |
| `normalize.css/normalize.css` | 6 KB | 1.8 KB | Element defaults, loaded after Bootstrap |
| `@openng/icons/openng-icons.css` | 17 KB | 2.9 KB | The icon set of Optimus and of most GT icons |

Stage 1 replaces Bootstrap with one file of our own; Stage 2 replaces Font Awesome with `@openng/icons`. Afterwards
the UI looks the same as before in the light and the dark scheme, apart from the differences listed in §7.2, and
there is one icon set.

## 1. Scope

In scope: the `frontend` and `grafiosch-host` projects of `frontend/angular.json`, `src/app/lib`, the application
code under `src/app`, the affected Playwright specs, and `frontend/CLAUDE.md`.

Out of scope:

- `gt-mobile` (Ionic, loads none of these files);
- a visual redesign. Where Bootstrap drew something, its values are kept as our own tokens. Unifying them with the
  Optimus tokens is a separate decision;
- `flag-icons` (§2, decision 6).

## 2. Decisions

| # | Decision | Reason |
|---|---|---|
| 1 | Bootstrap class names that are in use stay, defined in our own file `src/app/lib/base.css` | About 90 classes in roughly 80 files, and Playwright selects on `.alert-danger`, `.alert-warning`, `.alert-info` and `.alert-success` in about 20 places; renaming touches all of them for no visual gain |
| 2 | Bootstrap's Reboot is taken over in full, with `--bs-*` variables resolved | About 7 KB raw; 110 files use headings, `label`, `p`, `table` and form elements, and keeping all of Reboot removes the risk of a missed element default |
| 3 | The grid is complete: `col-1` to `col-12` and `col-md-1` to `col-md-12` | `dynamic-form-layout.component.ts` builds `col-md-` plus a number at run time, and `correlation.editing.support.ts` passes the number through; a partial set breaks forms silently |
| 4 | `btn`, `btn-primary`, `btn-secondary`, `btn-link` are not recreated | They sit on Optimus buttons (`pButton`, `p-button`), which Optimus already styles, or on two native buttons that become Optimus buttons |
| 5 | The attribute `data-bs-theme` becomes `data-theme` | Nothing of Bootstrap reads it any more; `gt.theme` stores the mode (`light`, `dark`, `system`), not the attribute name, so no stored choice is lost |
| 6 | `flag-icons` stays global | 2.4 KB gzip; the flag images are fetched only when shown. The class `fi fi-` plus country code is set directly in `stockexchange.table.component.ts`, `trading-calendar-rule-set-table.component.ts`, `security.edit.support.ts`, `stockexchange-edit.component.ts` and `generic-connector-def-edit.component.ts`, and travels from there through select options and group items that library components render, so a lazy stylesheet would need a loader in each of these paths |
| 7 | A replaced Font Awesome icon keeps its rendered size through the class `gt-icon` where its surroundings are not `1rem` | `.pi { font-size: 1rem }` in `lib/styles.css` would enlarge icons that Font Awesome drew at the inherited size, for example `0.75rem` in table cells |
| 8 | `text-danger` and `text-secondary` take scheme tokens instead of Bootstrap's fixed colors | Bootstrap's `#dc3545` and `#6c757d` reach only about 3.9:1 and 3.7:1 on the dark content background `#18181b`, below the 4.5:1 that `frontend/CLAUDE.md` requires |
| 9 | The `initial` budget is tightened, and a `bundle` budget for `styles` is added | Guards against Bootstrap-sized regressions |

## 3. Current state

### 3.1 Bootstrap classes in use

Inventory method: every token in `class`, `styleClass`, `[class.x]`, `[ngClass]` and string literals of
`src/app/**/*.{ts,html}` (without `*.spec.ts`) that matches a selector of `bootstrap.min.css`, plus the classes that
templates build by concatenation. Only classes that GT does not define itself, in a stylesheet or in component
`styles`, are listed; `gt-mobile` is excluded.

| Group | Classes |
|---|---|
| Grid | `container`, `container-fluid`, `row`, `col-1` … `col-12`, `col-md-1` … `col-md-12`, `gx-1`, `row-gap-2` |
| Spacing | `m-0`, `mb-0`, `mb-1`, `mb-2`, `mb-3`, `mt-2`, `mt-3`, `mt-4`, `ms-1`, `ms-2`, `ms-auto`, `me-1`, `me-2`, `me-3`, `mx-auto` |
| Flex and display | `d-flex`, `d-block`, `d-none`, `flex-wrap`, `align-items-center`, `justify-content-center`, `justify-content-end`, `justify-content-between`, `gap-2`, `gap-4`, `float-end`, `w-100` |
| Text | `text-end`, `text-center`, `text-uppercase`, `text-break`, `fst-italic`, `h6`, `text-muted`, `text-secondary`, `text-danger`, `text-danger-emphasis`, `text-info-emphasis`, `bg-info-subtle` |
| Alerts | `alert`, `alert-warning`, `alert-danger`, `alert-info`, `alert-success` |
| Forms | `form-control`, `form-control-sm`, `form-select`, `form-select-sm`, `form-check-input`, `form-label` |
| Other | `card`, `table`, `table-sm` |
| Buttons | `btn`, `btn-primary`, `btn-secondary`, `btn-link` (§4.6) |

The grid row carries the dynamic forms. `dynamic-form-layout.component.ts` renders every field into
`<div [class]="'small-padding col-md-' + (configValue.usedLayoutColumns ? configValue.usedLayoutColumns : 12)">`;
its host is `display: contents`, so that `div` is the flex child of the `.row` in `dynamic-form.component.ts` and
`signal-dynamic-form.component.ts`. Literal `usedLayoutColumns` values today are 1, 2, 4, 6, 7 and 8, and
`correlation.editing.support.ts` assigns a value passed in by its caller. `'col-' + field.field` in
`column-visibility-dialog.component.ts` is an element id, not a grid class.

`lib/dynamic-form` holds most form and alert uses: every plain dynamic-form input is a native
`<input class="form-control">` (`form-input.component.ts`), every select a native `<select class="form-select
form-select-sm">`, every checkbox a bare `<input type="checkbox" class="form-check-input">` without a `.form-check`
wrapper (`form-checkbox.component.ts`, `signal-form-checkbox.component.ts`). File fields carry the own class
`form-control-file-input`, not `form-control`. `input-sm` on the text fields and `control-label` are not selectors
of Bootstrap 5.3.9 and have no rule today; they stay as they are.

`lib/styles.css` already adjusts some of these classes: `.form-control` (`font-size: 0.75rem`, `padding: 1px 1px`),
`.form-select` (`padding: 3px 2.25rem 3px 3px`), `.mb-3`, `.mb-3.row`, `.out-border > .row` (resets the negative
row margins), `.bg-info-subtle a:link`. Apart from `.mb-3` (§4.1), those rules stay and keep overriding the new
definitions, so Bootstrap's font size and padding of the form fields remain invisible; what Bootstrap still draws
there is the border, background, focus ring, `:disabled`, `::placeholder` and the select arrow.

Classes of Bootstrap 4 that Bootstrap 5 no longer defines and that therefore do nothing today: `mr-1`
(`split.period.table.html`), `mr-2` and `ml-2` (`steps.component.ts`, `tenant.performance.eod.missing.component.ts`),
`mr-2` (`editable-table.component.ts`), `mr-3` (`gtnet-exchange-securities.component.ts`, next to PrimeFlex
leftovers `flex`, `surface-border` and `w-full` on a full-width element).

`p-3` and `mt-3` in `gnet-exchange-log.component.ts` are defined again in that component's `styles`.

No code loads Bootstrap's JavaScript, and no template uses `data-bs-toggle` or `data-bs-dismiss`.

### 3.2 Color scheme coupling

- `ThemeService.applyToDocument()` (`lib/theme/theme.service.ts`) writes `data-bs-theme` and `style.colorScheme` on
  `<html>`; `ThemeService.DARK_MODE_SELECTOR = '[data-bs-theme="dark"]'` is the `darkModeSelector` of Optimus in
  `src/app/app.component.ts` and `src/grafiosch-host/app.component.ts`.
- The pre-paint scripts in `src/index.html` and `src/grafiosch-host/index.html` write the same attribute;
  `lib/translator/nls.bootstrap.failure.ts` reads it to pick its palette. `gt-mobile` imports
  `showNlsBootstrapFailure` from that file and sets no such attribute, so its failure page always uses the light
  palette. The file name refers to the Angular start, not to the CSS framework.
- `lib/styles.css` switches the `--gt-*` tokens under `[data-bs-theme='dark']` and uses
  `var(--bs-danger-text-emphasis)` for `.p-error`.
- Bootstrap switches its own `--bs-*` variables on the attribute: link colors, `code` color, form field background,
  text and border, the select arrow image, card and table colors, the alert colors and the `text-*-emphasis` and
  `bg-*-subtle` utilities.
- `e2e/507-dark-mode.spec.ts` and `e2e/lib/047-theme-switch.spec.ts` read the attribute; `047` also reads
  `--bs-body-bg` to prove that the dark scheme reached Bootstrap.

### 3.3 Font Awesome icons in use

`fa-check` (18 files), `fa-chevron-circle-right` / `-down` (7 files each, the expand toggles of tables),
`fa-chevron-right` / `-down`, `fa-spinner`, `fa-lock`, `fa-globe`, `fa-trash`, `fa-question-circle`,
`fa-question-circle-o`, `fa-info-circle`, `fa-wrench`, `fa-users`, `fa-undo`, `fa-sliders`, `fa-sign-in`,
`fa-sign-out`, `fa-list`, `fa-lightbulb-o`, `fa-handshake-o`, `fa-filter`, `fa-file-pdf-o`, `fa-external-link`,
`fa-edit`, `fa-columns`, `fa-magic`, `fa-square-o` and `fa-check-square-o`, `fa-circle-o` and `fa-dot-circle-o`.
Modifiers: `fa-fw` (20 uses), `fa-spin` (`gnet-expanded.component.ts`), `fa-lg` and `fa-border`
(`time.series.chart.component.ts`).

The forms in which they appear:

- **Conditional check marks.** 18 templates bind `<i [class.fa]="value" [class.fa-check]="value">` in check columns,
  among them `configurable-table.component.ts`, `configurable-tree-table.component.ts` and
  `editable-table.component.ts`.
- **Constants.** `BaseSettings.ICONNAME_SQUARE_EMTPY` / `_CHECK` (`fa fa-square-o` / `fa fa-check-square-o`) and
  `AppSettings.ICONNAME_CIRCLE_EMTPY` / `_CHECK` (`fa fa-circle-o` / `fa fa-dot-circle-o`) are context menu icons,
  and menu logic compares the whole string, for example `item.icon === BaseSettings.ICONNAME_SQUARE_EMTPY` in
  `securityaccount.base.table.ts`. `AppSettings.ICONNAME_CHECK` has no reference.
- **Input defaults.** `expandedIcon` / `collapsedIcon` of `configurable-table.component.ts` and
  `editable-table.component.ts` (`fa fa-fw fa-chevron-circle-down` / `-right`) and of
  `configurable-tree-table.component.ts` (`fa fa-chevron-down` / `-right`).
- **Menu bar.** Top-level items of `menubar.component.ts` pass `fa fa-fw fa-…` as Optimus `icon`; the menu bar has
  `font-size: 1rem` (`body .p-menubar` in `lib/styles.css`).
- **Button icons.** `<i class="fa fa-sign-in" pButtonIcon>` and `<i class="fa fa-trash" pButtonIcon>` in
  `managed-clients-table-dialog.component.ts` and `shared-viewers-table-dialog.component.ts`; all other
  `pButtonIcon` children in the code are `pi` icons at `1rem`.
- **Confirm dialog.** `icon="fa fa-question-circle"` on `<p-confirmDialog>` in `maintree.html`; Optimus sizes that
  icon itself.
- **Comments and test data.** The JSDoc of `CellMark.iconClass` (`configurable-table.component.ts`, `'fa fa-magic'`)
  and of `iconClass` in `value.key.html.select.options.ts` (`'fa fa-globe'`); `css-class.helper.spec.ts` uses `fa-*`
  strings as test data.

### 3.4 Consumers

`grafiosch-host` loads the same Bootstrap and Font Awesome files and the same `lib/styles.css`, but not
`flag-icons`. It has no production budgets, and `npm run buildprod` does not build it. Graflandlord mirrors
`src/app/lib` read-only and loads Bootstrap, Font Awesome and `flag-icons` in its own `angular.json` (§8).

## 4. Stage 1 — Bootstrap

### 4.1 `src/app/lib/base.css`

A new library file takes Bootstrap's place as the first entry of `styles` in both projects of `angular.json`:

```json
"styles": [
  "src/app/lib/base.css",
  "node_modules/normalize.css/normalize.css",
  ...
]
```

The position keeps today's cascade: `normalize.css` still follows and wins on the element rules both define, and
`src/styles.css` and `lib/styles.css` still follow and win on the classes they adjust. The file starts with a comment
naming Bootstrap 5.3.9 as the source of the copied rules, with the line `Copyright 2011-2026 The Bootstrap Authors`
and the MIT license.

Every `var(--bs-…)` of the copied rules is resolved, in all three parts below: to a literal value where Bootstrap's
light and dark values are equal or only Bootstrap-internal (`--bs-border-width: 1px`, `--bs-border-radius:
0.375rem`, the component-local `--bs-alert-*`, `--bs-card-*`, `--bs-table-*`, `--bs-form-check-*` variables), to a
token of §4.2 where the schemes differ, and to an own custom property where Bootstrap uses the variable as a
coupling (the grid gutter, §4.1 part 2). A color written into `rgba(var(--bs-…-rgb), …)` becomes a plain
`var(--gt-…)`; a hex token inside `rgba()` is invalid CSS.

It holds three parts, in this order:

1. **Reboot** — the Reboot section of `bootstrap/dist/css/bootstrap.css` 5.3.9 from `*, *::before, *::after` to
   `[hidden]`, with these changes:
   - the class duplicates `.h1`–`.h5`, `.small` and `.mark` are dropped, `.h6` stays;
   - `body` keeps Bootstrap's font stack (`system-ui, -apple-system, "Segoe UI", Roboto, "Helvetica Neue",
     "Noto Sans", "Liberation Sans", Arial, sans-serif, "Apple Color Emoji", "Segoe UI Emoji", "Segoe UI Symbol",
     "Noto Color Emoji"`), `font-size: 1rem` and `font-weight: 400`; its color and background stay with the
     existing `body` rule of `lib/styles.css`;
   - `hr` stays as Bootstrap writes it — `color: inherit`, `border: 0`, `border-top: 1px solid`, `opacity: 0.25` —
     so the line follows the text color;
   - `a { color: var(--gt-link-color); text-decoration: underline; }` and
     `a:hover { color: var(--gt-link-hover-color); }`;
   - `code { color: var(--gt-code-color); }`; `mark` and `kbd` take Bootstrap's light literals, no template uses
     them.
2. **Utilities** — the classes of the groups Grid, Spacing, Flex and display, and Text of §3.1, each with the
   declarations of Bootstrap 5.3.9 including its `!important`. The grid:
   - `.row` sets `--gt-gutter-x: 1.5rem` and `--gt-gutter-y: 0`, is `display: flex; flex-wrap: wrap`, and has
     `margin-top: calc(-1 * var(--gt-gutter-y))` and horizontal margins of `calc(-0.5 * var(--gt-gutter-x))`;
   - `.row > *` sets `flex-shrink: 0`, `width: 100%`, `max-width: 100%`, horizontal padding of
     `calc(var(--gt-gutter-x) * 0.5)` and `margin-top: var(--gt-gutter-y)`; below `768px` every `col-md-*` column
     therefore takes the full row, as with Bootstrap;
   - `.gx-1` sets only `--gt-gutter-x: 0.25rem`; `.row-gap-2` sets `row-gap: 0.5rem !important`;
   - `col-1` … `col-12` set `flex: 0 0 auto` and `width` in twelfths at every width; `col-md-1` … `col-md-12` do
     the same only inside `@media (min-width: 768px)`. A `col-md-*` width outside that media query would fix
     narrow screens to several columns;
   - `.container` and `.container-fluid` have `width: 100%`, horizontal padding of `calc(var(--gt-gutter-x) * 0.5)`
     with `--gt-gutter-x: 1.5rem`, and `margin-inline: auto`; `.container` adds the maximum widths `540px`, `720px`,
     `960px`, `1140px` and `1320px` at the breakpoints `576px`, `768px`, `992px`, `1200px` and `1400px`;
     `.container-fluid` has no maximum width.

   `mb-3` is `margin-bottom: 4px !important`, the value `lib/styles.css` gives it today. The rule moves here and
   leaves `lib/styles.css`; `.mb-3.row` stays there. `p-3` is not added (§3.1); `gnet-exchange-log.component.ts` keeps
   its own `.p-3` and drops its own `.mt-3`, which repeats the `margin-top: 1rem` that `base.css` now defines.
3. **Components** — with Bootstrap's declarations and the colors of §4.2:
   - `alert` and its four variants;
   - `.card`: the box only — `display: flex`, `flex-direction: column`, `min-width: 0`, `word-wrap: break-word`,
     background `var(--gt-surface-bg)`, `border: 1px solid var(--gt-border-translucent-color)`, `border-radius:
     0.375rem`. No template uses `card-body`, `card-header` or the card cap color;
   - `.table` (width, `margin-bottom: 1rem`, `vertical-align: top`, border color), the cell rule
     `.table > :not(caption) > * > *` (`padding: 0.5rem 0.5rem`, color `var(--gt-emphasis-color)`, background
     `var(--gt-surface-bg)`, `border-bottom-width: 1px`), `.table > tbody`, `.table > thead` and
     `.table-sm > :not(caption) > * > *` (`padding: 0.25rem 0.25rem`). Striped, hover and bordered variants are not
     used and not copied;
   - `form-control` and `form-control-sm` with `:focus`, `:disabled` and `::placeholder`; the `[type=file]` and
     `::file-selector-button` rules are not copied;
   - `form-select` and `form-select-sm` with `:focus` and `:disabled`; the arrow comes from `--gt-select-arrow`, so
     the dark scheme swaps the image as Bootstrap does;
   - `form-check-input`: width and height `1em`, `margin-top: 0.25em`, `vertical-align: top`, `appearance: none`,
     background `var(--gt-surface-bg)` with `background-repeat: no-repeat`, `background-position: center`,
     `background-size: contain`, `border: 1px solid var(--gt-border-color)`, `print-color-adjust: exact`;
     `[type=checkbox]` adds `border-radius: 0.25em`; `:checked` sets background and border to
     `var(--gt-check-checked-bg)`, and `:checked[type=checkbox]` adds Bootstrap's white check mark as data-URI
     `background-image`; `:focus` and `:disabled` as Bootstrap writes them. The declarations
     `float: left; margin-left: -1.5em` belong to Bootstrap's `.form-check .form-check-input` and are not copied:
     GT's checkboxes have no `.form-check` wrapper, and on the bare class they would shift every checkbox left;
   - `form-label`.

### 4.2 Scheme tokens

New `--gt-*` tokens go into the existing token blocks of `lib/styles.css`, each with Bootstrap's light and dark
value. Tokens with one value for both schemes are defined in `:root` only.

| Token | Light | Dark | Used by |
|---|---|---|---|
| `--gt-link-color` | `#0d6efd` | `#6ea8fe` | `a` |
| `--gt-link-hover-color` | `#0a58ca` | `#8bb9fe` | `a:hover` |
| `--gt-code-color` | `#d63384` | `#e685b5` | `code` |
| `--gt-surface-bg` | `#fff` | `#212529` | `form-control`, `form-select`, `form-check-input`, `card`, table cells |
| `--gt-surface-color` | `#212529` | `#dee2e6` | `form-control`, `form-select` |
| `--gt-emphasis-color` | `#000` | `#fff` | table cells |
| `--gt-surface-disabled-bg` | `#e9ecef` | `#343a40` | disabled form fields |
| `--gt-border-color` | `#dee2e6` | `#495057` | form fields, `table` |
| `--gt-border-translucent-color` | `rgba(0, 0, 0, 0.175)` | `rgba(255, 255, 255, 0.15)` | `card` |
| `--gt-muted-color` | `rgba(33, 37, 41, 0.75)` | `rgba(222, 226, 230, 0.75)` | `text-muted`, `text-secondary`, placeholders |
| `--gt-focus-border-color` | `#86b7fe` | — | focused form fields |
| `--gt-focus-ring` | `0 0 0 0.25rem rgba(13, 110, 253, 0.25)` | — | focused form fields |
| `--gt-check-checked-bg` | `#0d6efd` | — | `form-check-input:checked` |
| `--gt-select-arrow` | data URI, stroke `#343a40` | data URI, stroke `#dee2e6` | `form-select` |
| `--gt-alert-success-bg` / `-border` / `-text` | `#d1e7dd` / `#a3cfbb` / `#0a3622` | `#051b11` / `#0f5132` / `#75b798` | `alert-success` |
| `--gt-alert-info-bg` / `-border` / `-text` | `#cff4fc` / `#9eeaf9` / `#055160` | `#032830` / `#087990` / `#6edff6` | `alert-info`, `bg-info-subtle`, `text-info-emphasis` |
| `--gt-alert-warning-bg` / `-border` / `-text` | `#fff3cd` / `#ffe69c` / `#664d03` | `#332701` / `#997404` / `#ffda6a` | `alert-warning` |
| `--gt-alert-danger-bg` / `-border` / `-text` | `#f8d7da` / `#f1aeb5` / `#58151c` | `#2c0b0e` / `#842029` / `#ea868f` | `alert-danger`, `text-danger-emphasis`, `.p-error` |

`text-danger` takes `--gt-loss-color`, `text-secondary` takes `--gt-muted-color` (decision 8).
`text-danger-emphasis` and `.p-error` keep the darker emphasis red of `--gt-alert-danger-text`; `.p-error` in
`lib/styles.css` changes from `var(--bs-danger-text-emphasis)` to `var(--gt-alert-danger-text)`.

### 4.3 Theme attribute

`data-bs-theme` becomes `data-theme`:

- `ThemeService.DARK_MODE_SELECTOR = '[data-theme="dark"]'`, `applyToDocument()` writes `data-theme`, and the class
  comment no longer names Bootstrap;
- the pre-paint scripts of `src/index.html` and `src/grafiosch-host/index.html`;
- `nls.bootstrap.failure.ts`, which keeps its name; `gt-mobile` keeps the light palette (§3.2);
- the dark token block and the comment above the `body` rule of `lib/styles.css`;
- `e2e/507-dark-mode.spec.ts` and `e2e/lib/047-theme-switch.spec.ts` read `data-theme`.

`047` stops reading `--bs-body-bg`. An empty custom property would satisfy its current assertion
`not.toBe('#fff')` without any dark rule having applied. It asserts instead that `--gt-surface-bg` resolves to
`#212529` and that the computed `background-color` of `body` is not `rgb(255, 255, 255)`. Its test title and
comment name the base styles and Optimus instead of Bootstrap.

After the change, `grep -rn "bs-theme\|--bs-" frontend/src frontend/e2e` finds nothing.

### 4.4 Bootstrap 4 leftovers

`mr-1` and `mr-2` become `me-1` and `me-2`, and `ml-2` becomes `ms-2` (§3.1). `mr-3` in
`gtnet-exchange-securities.component.ts` is removed instead: it sits on a full-width element, where a right margin
would push the search field away from the edge.

### 4.5 Spacing of the dialog button rows

`tenant.performance.eod.missing.component.ts` and `trading.calendar.html` place several `<p-button class="btn">`
side by side in `<div class="ui-dialog-buttonpane ui-widget-content flexRight">`. `.flexRight` has no gap, and the
rule `.p-dialog-buttonpane button { margin: 3px; }` in `src/styles.css` does not match the class
`ui-dialog-buttonpane`; the space between the buttons comes from the padding of `.btn` on the `p-button` host.
These two containers get `gap-2` when `btn` leaves the buttons.

### 4.6 Buttons

- `btn btn-primary` is removed from the `pButton` elements of `form-pbutton.component.ts` and
  `signal-form-button.component.ts`, where `ms-1` stays, and of `split.period.table.html`, where `mr-1` becomes
  `me-1` (§4.4).
- `btn` is removed from the `pButton` elements of `securitycurrency-search-and-set-table.component.ts`,
  `tenant-dividend-security-account-selection-dialog.component.ts` and `add.instrument.table.html`, and from the
  `p-button` hosts of `tenant.performance.eod.missing.component.ts` and `trading.calendar.html` (§4.5).
- The native `<button class="btn btn-secondary mt-2">` of `yaml-editor.component.ts` becomes
  `<button type="button" pButton severity="secondary" class="mt-2">` and keeps its `(click)` and `[disabled]`.
- The native `<button class="btn btn-link">` of `password-reset.component.ts` becomes
  `<p-button type="button" [link]="true" [label]="'SIGN_IN' | translate" (onClick)="backToLogin()">`; the `pButton`
  directive has no `link` input, and the component emits `onClick`, not `click`.
- Both components add `ButtonModule` from `@openng/optimus-ui/button` to their `imports`.

The submit and action buttons of every dynamic form lose Bootstrap's padding with `btn`. A visible difference is
settled with tokens in `lib/theme/compact.preset.ts`, not with a recreated `.btn`.

### 4.7 Cleanup

`node_modules/bootstrap/dist/css/bootstrap.min.css` leaves both `styles` arrays, and `bootstrap` leaves
`package.json` and `package-lock.json`. Comments that name Bootstrap are rewritten after what the code does: the
section heading "Bootstrap 5 form styling adjustments", the comments "Bootstrap Form-Control" and "Jumbotron
replacement for Bootstrap 5" in `lib/styles.css`, and the caption comments of `watchlist.data.html` and
`watchlist.indicator.html`, whose heading margin now comes from the Reboot part of `base.css`.

## 5. Stage 2 — Font Awesome

### 5.1 Icon mapping

| Font Awesome | `@openng/icons` |
|---|---|
| `fa-check` | `pi-check` |
| `fa-chevron-circle-right`, `fa-chevron-circle-down` | `pi-chevron-circle-right`, `pi-chevron-circle-down` |
| `fa-chevron-right`, `fa-chevron-down` | `pi-chevron-right`, `pi-chevron-down` |
| `fa-spinner` | `pi-spinner` |
| `fa-lock`, `fa-globe`, `fa-trash`, `fa-wrench`, `fa-users`, `fa-undo`, `fa-list`, `fa-filter`, `fa-external-link` | same name with `pi-` |
| `fa-question-circle`, `fa-question-circle-o` | `pi-question-circle` |
| `fa-info-circle` | `pi-info-circle` |
| `fa-sliders` | `pi-sliders-h` |
| `fa-sign-in`, `fa-sign-out` | `pi-sign-in`, `pi-sign-out` |
| `fa-lightbulb-o` | `pi-lightbulb` |
| `fa-handshake-o` | `pi-arrow-right-arrow-left` |
| `fa-file-pdf-o` | `pi-file-pdf` |
| `fa-edit` | `pi-pencil` |
| `fa-columns` | `pi-objects-column` |
| `fa-magic` | `pi-sparkles` |
| `fa-square-o`, `fa-check-square-o` | `pi-stop`, `pi-check-square` |
| `fa-circle-o`, `fa-dot-circle-o` | `pi-circle`, `pi-circle-on` |
| `fa-fw`, `fa-spin` | `pi-fw`, `pi-spin` |

The base class `fa` becomes `pi`; without it no glyph is drawn. `pi-fw` (`width: 1.28571429em; text-align: center`)
and `pi-spin` with its keyframes are part of `openng-icons.css`.

### 5.2 Size

`lib/styles.css` gets `.gt-icon { font-size: inherit; }` after the `.pi` rule. It goes on every former Font Awesome
icon whose surroundings are not `1rem`: table cells, context menu items, select options, form labels, the entity
limit table and edit, the watchlist UDF view and the spinner of `gnet-expanded.component.ts`. It does not go on the
`pButtonIcon` children of the two client dialogs, which then match the other button icons at `1rem`, on the
confirm dialog icon, which Optimus sizes, or on the top-level menu bar items, where `inherit` and `.pi` both give
`1rem`.

The forms of §3.3 are replaced like this:

- **Conditional check marks** become `<i class="gt-icon" [class.pi]="value" [class.pi-check]="value">`.
- **Constants** carry the whole class string, because menu logic compares it:

  | Constant | Value |
  |---|---|
  | `AppSettings.ICONNAME_CIRCLE_EMTPY` | `pi pi-circle gt-icon` |
  | `AppSettings.ICONNAME_CIRCLE_CHECK` | `pi pi-circle-on gt-icon` |
  | `BaseSettings.ICONNAME_SQUARE_EMTPY` | `pi pi-stop gt-icon` |
  | `BaseSettings.ICONNAME_SQUARE_CHECK` | `pi pi-check-square gt-icon` |

  `AppSettings.ICONNAME_CHECK` is deleted.
- **Input defaults** become `pi pi-fw gt-icon pi-chevron-circle-down` / `pi pi-fw gt-icon pi-chevron-circle-right`
  in `configurable-table.component.ts` and `editable-table.component.ts`, and `pi gt-icon pi-chevron-down` /
  `pi gt-icon pi-chevron-right` in `configurable-tree-table.component.ts`.
- **Menu bar** items become `pi pi-fw pi-…`.
- **Button icons** become `<i class="pi pi-sign-in" pButtonIcon>` and `<i class="pi pi-trash" pButtonIcon>`.
- **Confirm dialog** gets `icon="pi pi-question-circle"`.
- The reset icon of `time.series.chart.component.ts` (`fa fa-undo fa-border fa-lg`) becomes `pi pi-undo` with one
  class in that component's `styles` that copies `fa-lg` and `fa-border`: `font-size: 1.33333333em`,
  `line-height: 0.75em`, `padding: 0.2em 0.25em 0.15em`, `border: 0.08em solid var(--p-content-border-color)`,
  `border-radius: 0.1em`. Its `.input-row` is a flex container that centers the icon, so `fa-lg`'s
  `vertical-align: -15%` has no effect and is not copied.

Monochrome icons keep `currentColor` and therefore follow the scheme.

### 5.3 Cleanup

`node_modules/font-awesome/css/font-awesome.min.css` leaves both `styles` arrays, and `font-awesome` leaves
`package.json` and `package-lock.json`. The JSDoc examples of `CellMark.iconClass` and of `iconClass` in
`value.key.html.select.options.ts` name `pi` classes, and the test data of `css-class.helper.spec.ts` uses `pi`
classes.

The Playwright selectors change with the icons: `.fa-chevron-circle-right` in `125`, `440`, `470` and `495`;
`i.fa-trash` and `i.fa-sign-in` in `190` and `195`; `i.fa` in `285`; `.fa-check` in `330`; `.fa-undo` in `365`;
`.fa-info-circle` in `440`.

After the change, both searches find nothing:

```bash
grep -rnE "fa-[a-z]" frontend/src frontend/e2e --include=*.ts --include=*.html
grep -rnw "fa" frontend/src frontend/e2e --include=*.ts --include=*.html
```

The second search catches `[class.fa]`, `i.fa` and a bare `class="fa"`; outside Font Awesome the word does not occur
in these files.

## 6. Budgets

The budgets refer to the raw sizes that `ng build` reports, not to the gzip column. After Stage 1 the `initial`
budget of the `frontend` project (today `maximumWarning: 2.75mb`, `maximumError: 3.25mb`) is lowered by the raw
saving of Stage 1, after Stage 2 by the further saving of Stage 2. After Stage 2 a budget

```json
{ "type": "bundle", "name": "styles", "maximumWarning": "<measured + 10 %>", "maximumError": "<measured + 25 %>" }
```

is added, its values set from the measured `styles` size. `name` must be the name the build gives the global
stylesheet; the build log shows whether the budget was checked against it, and a budget whose name never appears
there guards nothing. Expected result: about 80 KB raw for the `styles` bundle, down from 320 KB. `grafiosch-host`
stays without production budgets.

## 7. Verification

### 7.1 Checks

- After each stage: `npm run buildprod`, `npx ng build grafiosch-host --configuration production`,
  `npm test`, `npx tsc -p tsconfig.spec.json --noEmit` and `npm run format:check` pass.
- Side-by-side screenshots before and after, light and dark scheme, in both desktop hosts: login, registration and
  password reset; watchlist with an expanded row; portfolio and cash account table; the security transaction dialog
  (columns of width 1, 4 and 8) and the cash transfer dialog; seasonality and period performance (width 4); a
  dynamic form with input, select, checkbox, suffix field, error message and submit button, also below `768px`
  width; a tab menu with its card; the dashboard; the algorithm strategy edit with the YAML editor; the spin-off
  preview table; a dialog with an `alert-warning`; the instrument search dialog; the trading calendar and the
  missing end-of-day data dialog with their button rows; a context menu with the square and circle icons.
  Switching the scheme in **Settings → Theme** works in both hosts.
- Single Playwright specs, run as the `e2e-test` skill describes.
  - Stage 1: `507`, `lib/047`, and the specs and helpers that select `.alert-*`, whose rules are new: `060`, `250`,
    `325`, `335`, `lib/035`, `e2e/lib/helpers.ts` and `e2e/lib/route-input.scenarios.ts` through a spec that
    registers a user, and `e2e/gtnet/global.setup.ts` and `e2e/gtnet-app/global.setup.ts` through the GTNet suites.
  - Stage 2: the specs of §5.3.

  The full roundtrip runs only on request, before the stage that closes the issue.

### 7.2 Accepted differences

The screenshot comparison does not treat these as faults:

- `text-danger` and `text-secondary` in their scheme tokens (decision 8);
- the gaps that `me-1`, `me-2` and `ms-2` add (§4.4) and the `gap-2` of the two button rows (§4.5);
- padding and size of Optimus buttons that lost `btn` (§4.6), within what `compact.preset.ts` settles;
- the icon shapes `pi-circle-on` (a filled disc instead of a ring with a dot), `pi-sparkles` (instead of a magic
  wand), `pi-objects-column` (a grid instead of three bars), `pi-arrow-right-arrow-left` (instead of a handshake, in
  `gnet.setup.table.component.ts`) and `pi-pencil` (instead of `fa-edit`'s pen on a sheet);
- the two client dialog button icons at `1rem` (§5.2).

## 8. Graflandlord

Graflandlord mirrors `src/app/lib`. When it takes the mirror after Stage 1, its `angular.json` replaces
`bootstrap.min.css` with `src/app/lib/base.css` in the same position, its `index.html` pre-paint script writes
`data-theme`, and `bootstrap` leaves its `package.json`. After Stage 2 the same holds for `font-awesome`. Its own
code outside the mirror is inventoried with the method of §3.1 first; classes or icons that this specification does
not cover are added to its own stylesheet or replaced there.

## 9. Documentation

`frontend/CLAUDE.md`:

- **Stage 1.** Section "Color schemes (light, dark, system)": the attribute is `data-theme`, and Bootstrap no longer
  appears in the list of what keys on it. A new rule: layout and form classes come from `lib/base.css`, which is not
  a full Bootstrap; a class missing there is added to it rather than reloading Bootstrap. The button example drops
  `class="btn"` from `<button pButton type="submit">`. The budget sentence names the new `initial` values.
- **Stage 2.** A new rule: icons come from `@openng/icons` only, and an icon in a surrounding smaller than `1rem`
  carries `gt-icon`. The budget sentence names the new `initial` values and the `styles` bundle budget.

The user manual is not affected.

## 10. Stages

### Stage 1 — Bootstrap

§4, §6 for Stage 1, §7 for Stage 1, §9 Stage 1.

### Stage 2 — Font Awesome

§5, §6 for Stage 2, §7 for Stage 2, §9 Stage 2.
