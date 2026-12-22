# Form for a Split in the Work List of Missing Security Actions — Specification

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`,
highest test script `V31__merger_security_action.sql`.

## 1. Purpose

GT collects hints to missing security actions as cases in a work list. The steps of a case come from GTNet peers and from
the research with a language model. **Record next step** opens the form of an ISIN change, a merger or a spin-off with the
known values. A split that keeps the ISIN has no such form: the administrator has to open the security, find its split
tab and type in date and ratio.

With this specification **Record next step** opens the split tab with the proposed split.

## 2. Current state the change lands on

- `SecurityActionStep` describes a step. The events `SPLIT` and `REVERSE_SPLIT` carry `actionDate`, `fromFactor` and
  `toFactor`. Only the research supplies such steps, since the GTNet dataset `security-action` contains recorded security
  actions and a split is none.
- `SecurityActionChainService.evaluate` regards a split as recorded if a `Securitysplit` with the same reduced ratio lies
  within `SecurityActionTerms.EVENT_SPLIT_DAYS` (5) of its date. As the next step it leads to `NEEDS_INPUT`, because
  `checkForm` adds the question `NO_FORM` for every split.
- `HintDetail.drafts` contains one form per variant of the next step. It is empty for a split.
- `SecurityActionHintTableComponent` opens `SecurityActionCreateDialogComponent` for **Record next step** and
  **Complete by hand**. `SecurityActionEvidenceComponent` shows the sources of a step in this dialog.
- `SecurityEditComponent` shows the splits in `SecuritysplitEditTableComponent`. Its `setDataList` takes the rows to
  display, whether they are changed, and the rows as read. A proposed change of splits is loaded this way.
- `SecuritysplitJpaRepositoryImpl.deleteAndCreateMultiple` compares the rows as read with the stored ones and answers a
  difference with HTTP 409. After a change it calls `SecurityActionHintService.refresh`, reloads the price history if
  necessary and enqueues the rebuild of the holdings.
- The same method removes the splits of an instrument for which `Security.canHaveSplitConnector` is false.

## 3. Evaluation

- `checkForm` treats a split like the other events: without date or ratio the question is `TERM_MISSING`, a date after
  today gives `FUTURE_DATE`, otherwise the step is `READY`. `isTermMissing` returns for `SPLIT` and `REVERSE_SPLIT`
  whether a factor is missing.
- `SecurityActionQuestion.NO_FORM` and the texts `HINT_QUESTION_NO_FORM` are removed. A change of the name counts as
  recorded, and no other event lacks a form. `result_json` may contain the removed value: a stored proposal with it has to
  remain readable, and the next evaluation replaces its questions.
- For an instrument for which `canHaveSplitConnector` is false the step stays `NEEDS_INPUT` with the new question
  `SPLIT_NOT_POSSIBLE`, because saving would remove its splits.

## 4. Proposed split

`HintDetail` gets the optional list `splitDrafts` with step key, date, factors and evidence, one entry per variant. It is
filled if the next step is a split with date and ratio and the instrument can have splits. `drafts` stays empty in this
case.

## 5. Frontend

- If `splitDrafts` is not empty, **Record next step** opens `SecurityEditComponent` on its split tab instead of the dialog
  of the security action. `setDataList` receives the stored rows together with the new one as changed rows, and the stored
  rows as the rows read.
- With several variants the administrator chooses one before the form opens. The choice shows date, ratio in words and the
  sources of each variant through `SecurityActionEvidenceComponent`. With a single variant the same view asks for a
  confirmation, so that the sources are seen before the form opens.
- A split with date but without ratio, or the reverse, is entered with **Complete by hand**, which opens the split tab with
  the stored rows only.
- After saving, the work list is read again and offers the next step of the case as after a recorded action. A split
  changed by somebody else in the meantime gives the message of `deleteAndCreateMultiple`, and the entries stay in the
  form.

## 6. Texts and documentation

- English and German texts for `SPLIT_NOT_POSSIBLE` and the choice of a variant in the bundles of
  `grafioschtrader-common`.
- The user manual describes the form under **Open hints** and drops the limitation that a split with an unchanged ISIN has
  to be entered in the split editor (`update-user-manual` skill).

## 7. Decisions

| Decision | Rationale |
|---|---|
| The existing split tab instead of a new form | It already checks the number of splits, conflicts and applied ISIN changes, and starts the reload of the history. |
| No security action for a split | A split needs no application by the tenants; `Securitysplit` is its only record. |
| Sources before the form | The split tab belongs to the security and knows no cases. |

## 8. Acceptance

The tests of the evaluation and of saving run against the test database.

1. A split with an unchanged ISIN, a date and a ratio as the next step is `READY`. Without a ratio it is `NEEDS_INPUT` with
   `TERM_MISSING`, with a future date `NEEDS_INPUT` with `FUTURE_DATE`.
2. **Record next step** opens the split tab with the stored rows and the new one. After saving, the case is evaluated again
   without a further action of the administrator and offers the following step, if there is one.
3. A split changed in the meantime is answered with HTTP 409, and the stored splits stay unchanged.
4. An instrument that cannot have splits gets no form and keeps its state `NEEDS_INPUT`.
5. A stored proposal that contains `NO_FORM` can still be read.
