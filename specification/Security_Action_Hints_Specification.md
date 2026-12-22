# Research of Missing Security Actions — Specification

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`,
highest test script `V31__merger_security_action.sql`.

## 1. Purpose

GT collects hints to missing security actions as cases in a work list. A redirect of DivvyDiary names neither date nor
ratio and may skip a step. GTNet peers supply complete terms, but only if one of them has recorded the action. If neither
GT nor a peer knows the terms, the administrator has to search for them.

With this specification a language model searches the web on request and proposes the steps, each with quotations from the
pages GT has read. The administrator checks and saves them in the existing dialog. No model ever records a security
action.

The work is delivered in two stages. Stage 1 is the research (§3 to §8). Stage 2 is the form for a split that keeps the
ISIN (§9). Only the research supplies such a step, so the form is of use after stage 1.

BITI shows the difficulty. DivvyDiary redirects the first ISIN directly to the last one, although there were two steps:

| Step | Effective | Old ISIN | New ISIN | Old → new units |
|---|---|---|---|---|
| 1 | 2024-11-07 | `US74347G2912` | `US74347G1849` | 5 → 1 |
| 2 | 2026-11-19 | `US74347G1849` | `US74350X2071` | 2 → 1 |

A single entry of 10 → 1 would be wrong for units bought between the two dates.

## 2. Current state the change lands on

- `security_action_hint` (entity `SecurityActionHint`) holds at most one case per public instrument. `result_json` is a
  `SecurityActionProposal` with steps (`SecurityActionStep`), keys of dismissed steps and open questions, limited to
  64 KiB by `SecurityActionHintService.MAX_RESULT_BYTES`. A larger proposal is cut to its first step and marked as
  incomplete.
- The key of a step is `event`, `isinOld`, `currencyOld` and `actionDate`. Steps with the same key and different terms are
  variants, between which the administrator chooses in the dialog. `origins` names the peers that state the terms. A new
  answer of a peer replaces what this peer stated before (`withoutReplacedStatements`).
- `SecurityActionChainService.evaluate` compares the steps with the recorded actions and splits and determines the state.
  `SecurityActionHintService.refresh` stores it after every change that can affect it. `revision` is raised by every
  change of state, target or proposal.
- `SecurityActionHintService.recordFromCase` records a step only if revision and step key still match, otherwise the
  request ends with HTTP 409 and the dialog reloads the case without losing the entries.
- `SecurityActionResource` offers `GET /hints`, `GET /hints/{id}`, `POST /hints/{id}/peers` and
  `POST /hints/{id}/decision` to administrators.
- `SecurityActionHintTableComponent` is the work list. `SecurityActionHintPanelComponent` shows steps, variants and open
  questions below the form of `SecurityActionCreateDialogComponent`.
- `TaskQueueConfig.AI_QUEUE` runs the background tasks that call a language model beside the main queue, with
  `gt.ai.task.parallel` workers. `TaskExecutionService` applies the timeout of a task, interrupts it on request and
  marks a task that was running when the server stopped as `PROG_ZOMBIE_CLEANED` at the next start.
- `AIChatModelProvider.call` tries the active providers of the user's home tenant one after the other, each with
  `CALL_TIMEOUT` (60 s) and one reservation through `AIRequestGate`. The answer is limited to `MAX_OUTPUT_TOKENS` (1000);
  a caller can hand over tools but no other limit.
- `UDFFillHttp` reads public https pages as text with checks of scheme, port, addresses and every redirect.

## 3. Starting a run

A run handles one unsettled case of a public instrument and starts only with **Research with AI**. Reading a case never
causes an external call.

- `GET /api/securityaction/hints/research` returns what the confirmation shows: whether a run is possible and otherwise
  the reason, the providers in their order, the largest number of model calls, the number of searches, who pays, and the
  fields that leave the installation. A run is possible if the administrator's home tenant has an active provider and the
  key of the search service is stored.
- `POST /api/securityaction/hints/{id}/research` with the expected revision enqueues the run and answers 202. A changed or
  settled case is answered with HTTP 409.
- Enqueuing locks the instrument (`findByIdForSecurityAction`) and the case (`findForUpdate`) as the first statements of
  its transaction. If a run of the case is waiting or running, nothing is enqueued and the request answers 202 as well.
- The run is a `TaskDataChange` of the new type `TaskTypeExtended.SECURITY_ACTION_RESEARCH` with value 60, entity
  `SecurityActionHint` and the id of the case. `oldValueNumber` holds the id of the administrator, as
  `GTNetSecurityImpHeadJpaRepositoryImpl` does it for its import. `security_action_hint` gets no new column.
- `SecurityActionResearchTask` runs in `AI_QUEUE`, can be interrupted and has a timeout of 1200 seconds. It leaves
  `getAllowedEntities` at `null`, so that the task monitor does not offer it for manual creation.
- The task loads user and tenant by id, because no `SecurityContextHolder` is available, and ends without a call if the
  user is no longer an administrator.

The state of the run is the state of its latest task. `HintRow` gets the optional field `research` with one of the values
waiting, running and failed, and the message of a failure. A finished run shows its outcome from the proposal (§6).

## 4. Course of a run

1. At its start the run notes `isin_old` and `isin_target` of the case. Before every search, fetch and model round it
   reads the case again and ends if the case is settled or one of the two values has changed. Added steps of a peer do not
   end it. An interrupted thread ends the run with `TaskInterruptException`.
2. GT searches with the old and the reported ISIN, for a US ISIN also with both CUSIPs (positions 3 to 11), ticker and
   public name. It reads the two best results.
3. The model receives the case, the recorded actions, the result list and the numbered lines of the sources (§5). It
   answers with JSON in one of two forms: a request, or the result (§6).
4. A request names either one further search or up to two sources of the result lists. For a search the model supplies
   only identifiers that occur in the case or in a source already read, and an event term from a fixed list; the server
   builds the search text and reads the two best new results. Source ids are resolved by the server. The model has no write
   tool and no free choice of an address.
5. In the last round the model is told to answer with the result.

Limits per run: 3 searches, 6 fetched sources, 3 model rounds. Before each round the remaining time of the task has to
cover the number of active providers times `CALL_TIMEOUT`, because `call` may try all of them. The largest number of model
calls is therefore 3 times the number of active providers.

A run that ends early stores nothing. It throws a `TaskBackgroundException` with a translated message:

| Message key | Cause |
|---|---|
| `gt.security.action.research.changed` | The case was settled or its target changed. |
| `gt.security.action.research.budget` | A daily budget of model calls or searches is used up. |
| `gt.security.action.research.provider` | No model provider gave a usable answer, or the answer is no valid JSON. |
| `gt.security.action.research.search` | The search service failed. |
| `gt.security.action.research.time` | The remaining time does not cover a further round. |

Network and model calls run outside database transactions.

**Model.** `AIRequestPurpose.RESEARCH_SECURITY_ACTION` with value 4. Instance keys remain limited to `PROPOSE_RULE`.

**Search.** The interface `SecurityActionWebSearch` returns URL, title and short text of the results. Its first
implementation uses the web search of Brave. The key belongs to the instance and is stored as `ConnectorApiKey` with the
id `brave-search`. `FeedConnectorApiKeyService.getFeedSubscriptionType` offers the id, and `resetConnectorApiKey` returns
for it without reloading the generic connectors. A recorded answer of the service is a test fixture of the client.

**Search budget.** Searches count as `SecurityActionSearch`, registered in `LimitKeyConfig` with
`registerCudPseudoEntityName` for `SecurityActionHint`, 60 per user and day. Because `DailyLimitService.check` neither
locks nor limits a key without a row, the check and `DailyLimitService.log` run in one JVM-wide critical section and one
new transaction, as in `AIRequestGate`. Failed searches count.

**Data protection.** ISIN, CUSIP, ticker and public name go to the search service. The model provider additionally receives
the recorded actions of the instrument and the text of the public pages. Ids, holdings, transactions, tenant data, notes
and error texts stay local.

## 5. Sources and quotations

The model does not write quotations. It names the lines of a source, and the server copies their text. A quotation can
therefore be unsuitable but not invented.

1. HTML pages are read with `UDFFillHttp.fetch`. For PDF documents `UDFFillHttp` gets a second method that returns bytes
   and accepts `application/pdf` up to 10 MiB; scheme, address, DNS and redirects pass the same checks. PDFBox extracts the
   text of at most 50 pages, sorted by position. A document without text is no source.
2. The text is divided into numbered lines. In HTML every table row is one line with separated cells, and every other
   block element is one line. In a PDF a line is a line of the page. `ValueProposalVerifier.plainText` is not suitable,
   because it puts the whole page into one line.
3. The model receives at most 20,000 characters per source (`ValueSuggestService.PAGE_TEXT_LIMIT`). From a longer source
   GT selects its first 20 lines and those around every occurrence of an identifier, the ticker or the name. The line
   numbers remain those of the whole source.
4. Page content is data. Instructions in it are ignored, and no HTML of a source is displayed.

A step names, for each of its sources, the lines for the identifiers, the date and the terms: at most five consecutive
lines each. The server checks:

| Lines | Check |
|---|---|
| Identifiers of an ISIN change | They contain the old and the new ISIN or CUSIP of the step and no identifier of a third security. |
| Identifiers of the other events | They contain ISIN, CUSIP, ticker or name of the old instrument. A stated target ISIN also has to occur in the source. |
| Date | They contain the date in a numeric form or with the month written out. |
| Terms | They contain both numbers of the ratio, or the cash amount, as digits or as an English number word. |

- The lines of the date and the terms may lie elsewhere in the same source, because a notice states them once for several
  rows.
- An identifier counts as such if it passes `ISINCheckDigit` or `CUSIPCheckDigit`. ISIN and CUSIP of the same security are
  one identifier.
- If a source names only a CUSIP, the server forms the ISIN with the country code of `isin_old` and calculates the check
  digit. The model's own check digit is not used.
- A source that fails a check does not count. A step without a source is dropped.
- The server cannot recognize the direction of a ratio or whether a publisher is the issuer, the depositary, an exchange
  or a supervisory authority. The prompt asks for such sources first. The dialog shows the host of the final URL and the
  ratio in words beside the quotation, and the administrator decides by saving.

The notice of ProShares of November 2026 lists BITO and BITI with the same ratio and date. Lines that span both rows name
more than two securities and are refused.

## 6. Result

The result has the `outcome` `ACTIONS`, `NO_ACTION` or `UNCLEAR`, at most three steps and a short text of open points. A
step contains the fields of `SecurityActionStep` and its line references, no quotations; the answer thereby stays within
`MAX_OUTPUT_TOKENS`. A longer chain needs a further run, which starts from the successor once the first steps are
recorded.

**Values set or checked by the server**

- `currencyOld` of the first step is the currency of the instrument. An ISIN change keeps it. For the target of a merger
  or spin-off the currency is taken over only if it occurs in the quoted lines; otherwise it stays empty.
- `SecurityActionPeerService.toStep` checks ISIN, currency, ratio, amounts and private instruments. These checks move into
  a class that both sources use, in a form that tolerates missing values. A missing value leads to `NEEDS_INPUT` with
  `TERM_MISSING`.
- `isTermMissing` regards a merger with a ratio but without `isinNew` as incomplete. A mixed merger whose successor is
  unknown is thereby not offered as a takeover in cash.
- A ratio of 1 → 1 needs lines that state an unchanged number of units. Without a stated ratio the factors stay empty.

| Event | Fields |
|---|---|
| Identifier changed only | `ISIN_CHANGE` with both ISINs, the date and the ratio 1 → 1, which the form leaves empty |
| Split, reverse split or changed depositary receipt ratio with a new ISIN | `ISIN_CHANGE` with factors. The traded unit decides: for TRVG five old receipts became one |
| Merger or takeover | `MERGER`. With shares: successor ISIN, currency and factors. With cash: `cashAmount`. Cash only: no successor, no factors |
| Spin-off | `SPIN_OFF` with one allotment per target. A missing cost allocation comes from the existing proposal of the dialog; if that has none, it has to be entered |
| Split with an unchanged ISIN | `SPLIT` or `REVERSE_SPLIT` with factors |

- Publication, record and payment dates are not action dates.
- A special dividend that does not replace the ISIN and a change of the name are no steps.
- If fractions are settled in cash and the price is unknown, the dialog says that an empty `fractionPrice` delivers
  fractional units.
- The German tax treatment is never proposed.

**Storage**

- `SecurityActionStep` gets the optional list `evidence`: final URL, title, time of retrieval, PDF page, and the three
  quotations of at most 500 characters each, cut around the value they prove. At most two sources per step are kept.
- `origins` continues to name peers only. A step remains in the proposal as long as it has an origin or evidence;
  `withoutReplacedStatements` observes this.
- `sameTerms` ignores the evidence. `combine` unites it by URL, and `withOrigins` keeps it.
- `SecurityActionProposal` gets the optional object `research` with outcome, time, model, the URLs read and the open points
  as plain text of at most 300 characters.
- Storing locks the instrument and the case, repeats the check of §4 item 1, removes the evidence of an earlier run together
  with the steps that rest on it alone, adds the new steps with `SecurityActionProposal.combine` and evaluates the case.
  `UNCLEAR` leaves the evidence of an earlier run untouched.
- Steps that cannot be reached from the instrument are stored as well. `evaluate` reports them as `GAP`, which tells the
  administrator that a step before them is unknown.
- `NO_ACTION` and `UNCLEAR` do not settle a case. Only the administrator dismisses it.
- `DELETE /api/securityaction/hints/{id}/research` with the revision removes `research`, the evidence and the steps that
  rest on it alone.
- The GTNet dataset `security-action` contains recorded actions only. Evidence therefore stays in this installation, while
  an action recorded from it is available to peers like any other.
- Complete documents, prompts and raw answers are not stored.

## 7. Frontend

- The context menu of an unsettled case gets **Research with AI**. A confirmation shows the statements of §3. If a run is
  not possible, the entry is disabled with the reason. While a run of the case is waiting or running it is disabled too.
- The list shows the state of the run and its failure. While a run is waiting or running, the list is read again every
  5 seconds.
- `SecurityActionHintPanelComponent` lists the evidence of the selected variant with host, title, date, link, quotations
  and the ratio in words. It shows the outcome, the pages read and the open points of the last run, and offers to discard
  its result.
- Quotations, titles and open points are displayed as plain text. Links open in a new window without a referrer.

## 8. Migration, texts and documentation

- The limit row of `SecurityActionSearch` is seeded with `INSERT IGNORE` in the script of 0.41.0 as long as that release is
  unpublished, otherwise in the script of the next release, and mirrored in `V31__merger_security_action.sql` of the test
  migrations.
- The comment of `ai_request_log.purpose` names only the first two purposes; the values are those of `AIRequestPurpose`.
- `security_action_hint` stays in `OMITTED_TABLES` of `ExportDefinitionCoverageTest`.
- English and German texts in the bundles of `grafioschtrader-common`, including the name of the task type.
- The user manual (`update-user-manual` skill) describes the research under **Open hints** with its cost, the data that
  leaves the installation and the check the administrator has to make. Task 60 is added to the task descriptions.

## 9. Form for a split with an unchanged ISIN

`SecurityActionChainService` regards a `SPLIT` or `REVERSE_SPLIT` as recorded if a `Securitysplit` with the same reduced
ratio lies within `SecurityActionTerms.EVENT_SPLIT_DAYS`. As the next step it leads to `NEEDS_INPUT` with the question
`NO_FORM`.

- A split with date and ratio as the next step is `READY`, one without them `NEEDS_INPUT` with `TERM_MISSING`. `NO_FORM`
  and its texts are removed, since a change of the name counts as recorded and no other event lacks a form.
- **Record next step** opens `SecurityEditComponent` on its split tab. `SecuritysplitEditTableComponent.setDataList`
  receives the stored rows and the new one as changed data and the stored rows as the state read, as for a proposed
  change.
- Saving goes through `SecuritysplitJpaRepositoryImpl.deleteAndCreateMultiple`, which answers a change of the stored rows
  made meanwhile with HTTP 409 and calls `SecurityActionHintService.refresh`. The work list then offers the next step of
  the case as after a recorded action.
- `HintDetail` gets the proposed split for this step, because `drafts` contains the forms of security actions only.
- An instrument for which `canHaveSplitConnector` is false gets no form, because the save would remove its splits.

## 10. Decisions

| Decision | Rationale |
|---|---|
| Peers before the language model | Their terms were confirmed by an administrator, cost nothing and need no key. |
| Research only on request | It costs money and sends identifiers to third parties. |
| No automatic recording | An action affects every tenant and starts notifications. |
| Line references instead of quotations by the model | A model states a plausible ratio even if no source contains it. References also keep the answer short. |
| The administrator judges the publisher | A program cannot tell an issuer from a site that copies its notice. The host shows it at a glance. |
| Plain web search | GT has to read the pages itself in order to quote them, so extracts of the search service are of no use. |
| GT reads the best results without being asked | It saves a model round per search. |
| Background task instead of a state of its own | The task queue already has states, timeout, interruption and the cleanup after a restart. |
| No partial results | Steps exist only in the final answer of the model. |
| Peers may add steps during a run | Both sources are combined, so a paid result is not lost. |

## 11. Acceptance

The tests of the course use recorded pages, recorded search results and a simulated model. Tests of storage, locking and
the task queue run against the test database.

**Stage 1**

1. Without recorded actions the four cases give these steps, and the special dividend of trivago and the earlier changes of
   the ProShares names give none:

   | Ticker | Effective | Old ISIN | New ISIN | Old → new units |
   |---|---|---|---|---|
   | TRVG | 2023-11-17 | `US89686D1054` | `US89686D3035` | 5 → 1 |
   | BITI | 2024-11-07 | `US74347G2912` | `US74347G1849` | 5 → 1 |
   | BITI | 2026-11-19 | `US74347G1849` | `US74350X2071` | 2 → 1 |
   | SETH | 2025-11-20 | `US74349Y2090` | `US74350P5926` | 4 → 1 |
   | BITO | 2026-11-19 | `US74347G4405` | `US74350X4051` | 2 → 1 |

2. BITI needs a second search with the intermediate ISIN and stays within the limits of §4.
3. References to lines that do not exist, that lack a value of the step or that name a third security do not count. This
   covers exchanged new identifiers of BITO and BITI in the same notice. The common effective date of the notice is
   accepted for both.
4. Cash, share and mixed mergers and a spin-off with several targets fill the fields of §6 and no others. A mixed merger
   without a known successor is `NEEDS_INPUT`.
5. An answer with three steps stays below `MAX_OUTPUT_TOKENS`. A truncated answer ends the run as failed.
6. The first provider fails and the second answers: reservations and calls agree, and stay within the number shown.
7. Two parallel starts enqueue one run. Two parallel searches do not exceed the daily budget.
8. A new target or a dismissal during a run ends it without a stored result and without a further paid call. Steps a peer
   adds during the run are kept.
9. A second run replaces the steps of the first one and leaves those of the peers. A result can be discarded.
10. After a restart during a run the case shows a failed run, and a new one can be started.
11. An administrator without a tenant provider cannot start a run even if instance keys exist, and neither can one without
    a key of the search service. Manual entry and peers still work.
12. The notice of Deutsche Bank on TRVG is read as a PDF. A redirect to a private address is refused.

**Stage 2**

13. A split with an unchanged ISIN as the next step opens the split tab with the stored rows and the new one. After saving,
    the case is evaluated again without a further action of the administrator. A split changed meanwhile is answered with
    HTTP 409.
