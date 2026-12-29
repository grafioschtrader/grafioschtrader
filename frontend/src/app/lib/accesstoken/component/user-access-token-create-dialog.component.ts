import { Component, OnInit, signal, output, input, inject } from '@angular/core';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { ButtonModule } from '@openng/optimus-ui/button';
import { MessageModule } from '@openng/optimus-ui/message';
import { SimpleEditBase } from '../../edit/simple.edit.base';
import { DYNAMIC_FORM_IMPORTS } from '../../dynamic-form/dynamic-form.imports';
import { DynamicFieldModelHelper } from '../../helper/dynamic.field.model.helper';
import { ClassDescriptorInputAndShow } from '../../dynamicfield/field.descriptor.input.and.show';
import { FieldConfig } from '../../dynamic-form/models/field.config';
import { AppHelper } from '../../helper/app.helper';
import { TranslateHelper } from '../../helper/translate.helper';
import { MessageToastService } from '../../message/message.toast.service';
import { InfoLevelType } from '../../message/info.leve.type';
import { HelpIds } from '../../help/help.ids';
import { ProcessedActionData } from '../../types/processed.action.data';
import { ProcessedAction } from '../../types/processed.action';
import { UserAccessTokenService } from '../service/user-access-token.service';
import { UserAccessTokenCreated } from '../model/user-access-token';
import { DynamicFieldHelper } from '../../helper/dynamic.field.helper';
import { requireFormControl } from '../../dynamic-form/models/form-control-access';
import { ValueKeyHtmlSelectOptions } from '../../dynamic-form/models/value.key.html.select.options';

/**
 * Creates a personal access token. The form comes from the backend definition of the creation request. After a
 * successful creation the form gives way to the token itself, which is shown this one time only and can be copied.
 * The table is told at once through {@link tokenCreated}, so it shows the new row however the dialog is closed;
 * copying the token closes the dialog.
 *
 * The scope is chosen here: READ for the reading tools, WRITE additionally for the writing tools of the application,
 * WRITE_EXTERNAL additionally for tools that call addresses named by the client or create data other users see. A token
 * that may write lives at most {@link MAX_WRITE_DAYS} days, so choosing one of them lowers a longer lifetime to that
 * bound; the server checks the bound of the scope again.
 */
@Component({
  selector: 'user-access-token-create-dialog',
  imports: [DialogModule, ...DYNAMIC_FORM_IMPORTS, TranslateModule, ButtonModule, MessageModule],
  template: `<p-dialog
    [header]="'ACCESS_TOKEN_CREATE' | translate"
    [visible]="visibleDialog()"
    [style]="{ width: '560px' }"
    [modal]="true"
    appendTo="body"
    (onShow)="onShow($event)"
    (onHide)="onHide($event)">
    @if (!created()) {
      <dynamic-form
        [config]="config"
        [formConfig]="formConfig"
        [translateService]="translateService"
        #form="dynamicForm"
        (submitBt)="submit($event)" />
      @if (scopeHint(); as hint) {
        <p-message severity="info" [text]="hint | translate" />
      }
    } @else {
      <p-message severity="warn" [text]="'ACCESS_TOKEN_SHOWN_ONCE' | translate" />
      <div style="display: flex; gap: 0.5rem; align-items: center; margin-top: 0.75rem">
        <input
          type="text"
          readonly
          [value]="created()?.plainToken"
          style="flex: 1; font-family: monospace"
          aria-label="token" />
        <p-button [label]="'ACCESS_TOKEN_COPY' | translate" (onClick)="copyToken()" />
      </div>
    }
  </p-dialog>`
})
export class UserAccessTokenCreateDialogComponent extends SimpleEditBase implements OnInit {
  public translateService: TranslateService = inject(TranslateService);
  private messageToastService: MessageToastService = inject(MessageToastService);
  private userAccessTokenService: UserAccessTokenService = inject(UserAccessTokenService);

  readonly formDefinition = input.required<ClassDescriptorInputAndShow>();
  /** Emitted as soon as the server created the token, while the dialog still shows it. */
  readonly tokenCreated = output<void>();
  /** Set once the server created the token; it is held only as long as this dialog is open. */
  readonly created = signal<UserAccessTokenCreated | null>(null);
  /** Text key that says what a token of the selected scope allows, null for READ. */
  readonly scopeHint = signal<string | null>(null);

  private static readonly SCOPE_HINTS: Record<string, string> = {
    WRITE: 'ACCESS_TOKEN_WRITE_HINT',
    WRITE_EXTERNAL: 'ACCESS_TOKEN_EXTERNAL_HINT'
  };

  /** Upper lifetime bound of a token that may write, the same as UserAccessToken.MAX_WRITE_EXPIRES_IN_DAYS on the server. */
  static readonly MAX_WRITE_DAYS = 90;

  constructor() {
    super(HelpIds.HELP_INTRO_SETTINGS_AI_ASSISTANT);
  }

  ngOnInit(): void {
    this.destroyRef.onDestroy(() => this.created.set(null));
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 5, this.helpLink.bind(this));
    const fields = DynamicFieldModelHelper.createFieldsFromClassDescriptorInputAndShow(
      this.translateService,
      this.formDefinition(),
      '',
      true
    ) as FieldConfig[];
    const scope = DynamicFieldHelper.createFieldSelectString('scope', 'SCOPE', true);
    scope.valueKeyHtmlOptions = ['READ', 'WRITE', 'WRITE_EXTERNAL'].map(
      (key) => new ValueKeyHtmlSelectOptions(key, this.translateService.instant(key))
    );
    // The scope follows the name, before the lifetime it bounds
    fields.splice(Math.min(1, fields.length - 1), 0, scope);
    this.config = fields;
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config);
  }

  override onShow(event: unknown): void {
    this.created.set(null);
    super.onShow(event);
  }

  protected override initialize(): void {
    const form = this.form();
    if (form) {
      form.setDefaultValuesAndEnableSubmit();
      form.setValue('scope', 'READ');
      form.setValue('expiresInDays', 90);
      this.scopeHint.set(null);
      requireFormControl(this.configObject.scope)
        .valueChanges.pipe(this.untilDialogClosed())
        .subscribe((scope: string) => {
          this.scopeHint.set(UserAccessTokenCreateDialogComponent.SCOPE_HINTS[scope] ?? null);
          const days = requireFormControl(this.configObject.expiresInDays).value;
          if (this.scopeHint() && days > UserAccessTokenCreateDialogComponent.MAX_WRITE_DAYS) {
            form.setValue('expiresInDays', UserAccessTokenCreateDialogComponent.MAX_WRITE_DAYS);
          }
        });
    }
  }

  submit(value: { [name: string]: any }): void {
    this.userAccessTokenService
      .create({ tokenName: value['tokenName'], scope: value['scope'] || 'READ', expiresInDays: value['expiresInDays'] })
      // The server may already have saved it, but its one-time answer belongs only to this open dialog.
      .pipe(this.untilDialogClosed())
      .subscribe({
        next: (created) => {
          this.created.set(created);
          this.tokenCreated.emit();
        },
        error: () => (this.configObject.submit.disabled = false)
      });
  }

  async copyToken(): Promise<void> {
    const created = this.created();
    if (!created) return;
    await navigator.clipboard.writeText(created.plainToken);
    if (this.destroyRef.destroyed || this.created() !== created) return;
    this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'ACCESS_TOKEN_COPIED');
    // Copied is done: the clear text leaves the screen, and the table reloads once more
    this.created.set(null);
    this.closeDialog.emit(new ProcessedActionData(ProcessedAction.CREATED));
  }

  override onHide(event: any): void {
    const action = this.created() ? ProcessedAction.CREATED : ProcessedAction.NO_CHANGE;
    this.created.set(null);
    this.renewDialogSession();
    if (this.visibleDialog()) {
      this.closeDialog.emit(new ProcessedActionData(action));
    }
  }
}
