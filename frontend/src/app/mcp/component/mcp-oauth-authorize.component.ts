import { HttpErrorResponse } from '@angular/common/http';
import { Component, computed, DestroyRef, inject, OnInit, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { MessageModule } from '@openng/optimus-ui/message';
import { CheckboxChangeEvent, CheckboxModule } from '@openng/optimus-ui/checkbox';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { BaseSettings } from '../../lib/base.settings';
import { GlobalSessionNames } from '../../lib/global.session.names';
import { McpOAuthService, OAuthAuthorizationRequest, OAuthValidationResponse } from '../service/mcp-oauth.service';

type PageState = 'checking' | 'consent' | 'error' | 'redirecting';

/**
 * The authorization endpoint of the MCP server's OAuth authorization, as a page. A client such as ChatGPT sends the
 * user here with its authorization request in the query. The page has the request validated, sends the user through
 * the login first when necessary and comes back afterwards, shows what the client asks for and, after the user's
 * decision, returns the browser to the client with a code or an error.
 *
 * <p>
 * A request whose client or redirect address cannot be verified is never redirected; the page shows the error itself,
 * so GT cannot be used to send someone to an arbitrary address.
 * </p>
 *
 * <p>
 * A client that asks for mcp.write receives writing only when the user ticks the box, which is never preselected. The
 * same holds for mcp.external, whose box can be ticked only together with the first one, because it includes writing. A
 * user whose home tenant is read-only is not offered the boxes and is told that only reading can be granted.
 * </p>
 */
@Component({
  selector: 'mcp-oauth-authorize',
  imports: [FormsModule, TranslateModule, ButtonModule, MessageModule, CheckboxModule],
  template: `
    <div style="max-width: 640px; margin: 2rem auto; padding: 0 16px">
      <h2>{{ 'MCP_OAUTH_TITLE' | translate }}</h2>
      @let pageState = state();
      @switch (pageState) {
        @case ('checking') {
          <p>{{ 'MCP_OAUTH_CHECKING' | translate }}</p>
        }
        @case ('redirecting') {
          <p>{{ 'MCP_OAUTH_REDIRECTING' | translate }}</p>
        }
        @case ('error') {
          <p-message severity="error" [text]="errorKey() | translate" />
        }
        @case ('consent') {
          @if (validation(); as request) {
            <p>
              <b>{{
                'MCP_OAUTH_QUESTION' | translate: { clientName: request.clientName, clientHost: request.clientHost }
              }}</b>
            </p>
            <p>{{ 'MCP_OAUTH_SCOPE_READ' | translate }}</p>
            @if (writeRequested()) {
              @if (readOnlyUser) {
                <p-message severity="info" [text]="'MCP_OAUTH_WRITE_UNAVAILABLE' | translate" />
              } @else {
                <div style="display: flex; gap: 0.5rem; align-items: flex-start; margin-bottom: 0.5rem">
                  <p-checkbox
                    [binary]="true"
                    inputId="mcpAllowWrite"
                    [disabled]="deciding()"
                    (onChange)="onAllowWrite($event)" />
                  <label for="mcpAllowWrite">{{ 'MCP_OAUTH_ALLOW_WRITE' | translate }}</label>
                </div>
                @if (externalRequested()) {
                  <div style="display: flex; gap: 0.5rem; align-items: flex-start; margin-bottom: 0.5rem">
                    <p-checkbox
                      [binary]="true"
                      inputId="mcpAllowExternal"
                      [ngModel]="allowExternal()"
                      [disabled]="deciding() || !allowWrite()"
                      (onChange)="onAllowExternal($event)" />
                    <label for="mcpAllowExternal">{{ 'MCP_OAUTH_ALLOW_EXTERNAL' | translate }}</label>
                  </div>
                }
                @if (!allowWrite()) {
                  <p>{{ 'MCP_OAUTH_READ_ONLY_HINT' | translate }}</p>
                }
              }
            }
            <p>{{ 'MCP_OAUTH_DURATION' | translate }}</p>
            <ul>
              <li>{{ 'ACCESS_TOKEN_NOTICE_PROVIDER' | translate }}</li>
              <li>{{ 'ACCESS_TOKEN_NOTICE_LOCAL' | translate }}</li>
              <li>{{ 'ACCESS_TOKEN_NOTICE_REVOKE' | translate }}</li>
              <li>{{ 'ACCESS_TOKEN_NOTICE_SHARED' | translate }}</li>
              <li>{{ 'ACCESS_TOKEN_NOTICE_HOME_TENANT' | translate }}</li>
            </ul>
            @if (demoAccount) {
              <p-message severity="info" [text]="'g.demo.func.not.available' | translate" />
            }
            <div style="display: flex; gap: 0.5rem">
              @if (!demoAccount) {
                <p-button [label]="'MCP_OAUTH_APPROVE' | translate" [disabled]="deciding()" (onClick)="decide(true)" />
              }
              <p-button
                [label]="'MCP_OAUTH_DENY' | translate"
                severity="secondary"
                [disabled]="deciding()"
                (onClick)="decide(false)" />
            </div>
          }
        }
        @default never;
      }
    </div>
  `
})
export class McpOAuthAuthorizeComponent implements OnInit {
  private route = inject(ActivatedRoute);
  private router = inject(Router);
  private mcpOAuthService = inject(McpOAuthService);

  readonly state = signal<PageState>('checking');
  readonly errorKey = signal<string | null>(null);
  readonly validation = signal<OAuthValidationResponse | null>(null);
  readonly deciding = signal(false);
  /** The user's choice to grant writing; never preselected. */
  readonly allowWrite = signal(false);
  /** The user's choice to let GT call addresses the client names and to save shared connectors; never preselected. */
  readonly allowExternal = signal(false);
  private readonly requestedScopes = computed(() => (this.validation()?.scope ?? '').split(' '));
  /** Whether the client asked for mcp.write, as the validation reports the requested scope. */
  readonly writeRequested = computed(() => this.requestedScopes().includes('mcp.write'));
  /** Whether the client asked for mcp.external, which includes mcp.write. */
  readonly externalRequested = computed(() => this.requestedScopes().includes('mcp.external'));
  /** A read-only home tenant can only grant reading; the server enforces it as well. */
  protected readonly readOnlyUser = inject(GlobalparameterService).isReadOnlyUser();
  /**
   * A demo account is offered only the refusal, which returns to the client. The backend answers an approval of a demo
   * account with access_denied anyway.
   */
  protected readonly demoAccount = sessionStorage.getItem(GlobalSessionNames.DEMO_ACCOUNT) === 'true';

  private readonly destroyRef = inject(DestroyRef);

  ngOnInit(): void {
    if (!sessionStorage.getItem(GlobalSessionNames.JWT)) {
      // The login comes back to this page with the same query
      sessionStorage.setItem(GlobalSessionNames.RETURN_AFTER_LOGIN, this.router.url);
      this.router.navigate(['/' + BaseSettings.LOGIN_KEY]);
      return;
    }
    const q = this.route.snapshot.queryParamMap;
    const request: OAuthAuthorizationRequest = {
      response_type: q.get('response_type'),
      client_id: q.get('client_id'),
      redirect_uri: q.get('redirect_uri'),
      state: q.get('state'),
      code_challenge: q.get('code_challenge'),
      code_challenge_method: q.get('code_challenge_method'),
      scope: q.get('scope'),
      resource: q.get('resource')
    };
    this.mcpOAuthService
      .validate(request)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (response) => this.handleValidation(response),
        error: (error: HttpErrorResponse) => this.handleValidation(error.error, error.status)
      });
  }

  private handleValidation(response: OAuthValidationResponse, status?: number): void {
    if (response?.authorizationRequestId) {
      this.validation.set(response);
      this.state.set('consent');
    } else if (response?.redirect) {
      this.goTo(response.redirect);
    } else {
      this.showError(status, response?.error);
    }
  }

  private showError(status: number | undefined, error: string | undefined): void {
    if (status === 404) {
      this.errorKey.set('MCP_OAUTH_ERROR_NOT_AVAILABLE');
    } else if (status === 429 || status === 503) {
      this.errorKey.set('MCP_OAUTH_ERROR_UNAVAILABLE');
    } else {
      this.errorKey.set(error === 'invalid_redirect_uri' ? 'MCP_OAUTH_ERROR_REDIRECT' : 'MCP_OAUTH_ERROR_CLIENT');
    }
    this.state.set('error');
  }

  onAllowWrite(event: CheckboxChangeEvent): void {
    this.allowWrite.set(!!event.checked);
    if (!event.checked) {
      this.allowExternal.set(false);
    }
  }

  onAllowExternal(event: CheckboxChangeEvent): void {
    this.allowExternal.set(!!event.checked);
  }

  decide(approve: boolean): void {
    const validation = this.validation();
    const requestId = validation?.authorizationRequestId;
    if (!requestId || this.deciding()) return;
    this.deciding.set(true);
    const allowWrite = approve && this.writeRequested() && !this.readOnlyUser && this.allowWrite();
    this.mcpOAuthService
      .consent(requestId, approve, allowWrite, allowWrite && this.externalRequested() && this.allowExternal())
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (response) => this.goTo(response.redirect),
        error: () => this.deciding.set(false)
      });
  }

  private goTo(redirect: string | undefined): void {
    if (!redirect) {
      this.showError(undefined, undefined);
      return;
    }
    this.state.set('redirecting');
    window.location.assign(redirect);
  }
}
