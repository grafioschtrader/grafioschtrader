import {
  DestroyRef,
  Directive,
  OnInit,
  afterNextRender,
  inject,
  input,
  output,
  signal,
  viewChild
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateService } from '@ngx-translate/core';
import { Observable } from 'rxjs';
import { dynamicFormToken } from '../../lib/dynamic-form/models/dynamic-form-api';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { FormBase } from '../../lib/edit/form.base';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TransformedError } from '../../lib/login/service/transformed.error';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { SecurityActionApplication } from '../model/security-action.model';
import { SecurityActionService } from '../service/security-action.service';

/**
 * Preview and confirmation of one security action of the current tenant. The dialog of a single action and the dialog
 * that leads through a chain show the same panel, so that both confirm the same plan version. The server refuses the
 * confirmation when anything changed since the preview; the panel then loads the preview again and keeps the reason
 * visible.
 *
 * @template P - The preview the server returns for the type of the action
 */
@Directive()
export abstract class ApplyPanelBase<P extends { accounts: readonly unknown[] }> extends FormBase implements OnInit {
  readonly actionId = input.required<number>();
  /** The action was applied for the tenant. */
  readonly applied = output<void>();

  readonly preview = signal<P | null>(null);
  readonly busy = signal(false);
  /** Why the last preview or booking failed, in the language of the user */
  readonly failure = signal<string | null>(null);
  readonly form = viewChild.required(dynamicFormToken<SignalDynamicFormComponent<Record<string, never>>>());

  protected readonly actions = inject(SecurityActionService);
  protected readonly gps = inject(GlobalparameterService);
  protected readonly toast = inject(MessageToastService);
  protected readonly translateService = inject(TranslateService);
  private readonly destroyRef = inject(DestroyRef);
  /** The preview as last shown, whose entries survive a reload that fails */
  private lastShown: P | null = null;

  /** Help page of the action type */
  protected abstract readonly helpId: string;
  /** Translation key of the button that applies the action */
  protected abstract readonly submitKey: string;

  constructor() {
    super();
    // The form is a child of the view, its button exists only after the first rendering
    afterNextRender(() => this.load());
  }

  ngOnInit(): void {
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 4, () =>
      this.gps.toExternalHelpWebpage(this.gps.getUserLang(), this.helpId)
    );
    this.config = [DynamicFieldHelper.createSubmitButton(this.submitKey)];
  }

  /** Requests the preview and whatever the panel needs with it. */
  protected abstract fetchPreview(): Observable<P>;

  /** Confirms the preview shown. */
  abstract apply(): void;

  /**
   * Hook for a panel with entries of the user: carries them over to a preview loaded again.
   *
   * @param preview - The new preview
   * @param _previous - The preview with the entries of the user, null on the first load
   */
  protected withEntries(preview: P, _previous: P | null): P {
    return preview;
  }

  retry(): void {
    this.failure.set(null);
    this.load();
  }

  /** Whether the preview can be confirmed. */
  protected canApply(): boolean {
    return !this.busy() && !!this.preview()?.accounts.length;
  }

  /**
   * Sends the confirmation. A refusal loads the preview again for a fresh review.
   *
   * @param request - The request that applies the action
   * @param succeeded - Tells the user the outcome
   */
  protected submit(
    request: Observable<SecurityActionApplication>,
    succeeded: (application: SecurityActionApplication) => void
  ): void {
    this.failure.set(null);
    this.setBusy(true);
    request.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (application) => {
        succeeded(application);
        this.applied.emit();
      },
      error: (error: unknown) => {
        this.failure.set(this.textOf(error));
        this.load();
      }
    });
  }

  private load(): void {
    this.lastShown = this.preview() ?? this.lastShown;
    this.preview.set(null);
    this.setBusy(true);
    this.fetchPreview()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (preview) => {
          this.preview.set(this.withEntries(preview, this.lastShown));
          this.setBusy(false);
        },
        error: (error: unknown) => {
          this.failure.set(this.textOf(error));
          this.setBusy(false);
        }
      });
  }

  private textOf(error: unknown): string {
    if (error instanceof TransformedError) {
      return error.msgKey ? this.translateService.instant(error.msgKey, error.interpolateParams) : error.msg;
    }
    return String(error);
  }

  private setBusy(busy: boolean): void {
    this.busy.set(busy);
    if (!busy) this.form().enableSubmit();
    this.form().setButtonState('submit', { disabled: !this.canApply() });
  }
}
