import { Observable } from 'rxjs';
import { inject, Service } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { GlobalparameterService } from '../../services/globalparameter.service';
import { User } from '../../entities/user';
import { Router } from '@angular/router';
import { ChangePasswordDTO } from '../model/change.password.dto';
import { GlobalSessionNames } from '../../global.session.names';
import { catchError } from 'rxjs/operators';
import { HttpContext, HttpHeaders, HttpResponse } from '@angular/common/http';
import { SKIP_AUTH_HEADERS } from './auth.http.interceptor';
import { BaseAuthService } from './base.auth.service';
import { UserOwnProjection } from '../../entities/projection/user.own.projection';
import { SuccessfullyChanged } from '../model/successfully.changed';
import { AppHelper } from '../../helper/app.helper';
import { Optimus } from '@openng/optimus-ui/config';
import { BaseSettings } from '../../base.settings';
import { AfterLoginHandler } from './after-login.handler';
import { ConfigurationWithLogin, ReleaseUpdate } from '../model';
import { InfoLevelType } from '../../message/info.leve.type';
import { UserSettingsService } from '../../services/user.settings.service';
import type { LoginMethods, PasskeyCredentialJSON, PasskeyOptions } from '../../signinsecurity/model/sign-in-security';

@Service()
export class LoginService extends BaseAuthService<User> {
  private router = inject(Router);
  translateService = inject(TranslateService);
  private gps = inject(GlobalparameterService);
  private optimusConfig = inject(Optimus);
  private userSettingsService = inject(UserSettingsService);
  private afterLoginHandler = inject(AfterLoginHandler, { optional: true });

  public static setGlobalLang(translateService: TranslateService, optimusConfig: Optimus): void {
    const language = sessionStorage.getItem(GlobalSessionNames.LANGUAGE);
    if (language && translateService.getLangs().includes(language)) {
      translateService.use(language).subscribe((params) => console.log('loaded'));
    } else {
      translateService.use(
        AppHelper.getNonUserDefinedLanguage(translateService.getBrowserLang(), AppHelper.getStoredUiLanguages())
      );
    }
    translateService.get('optimus').subscribe((res) => optimusConfig.setTranslation(res));
  }

  /**
   * Signs in with e-mail and password.
   *
   * @param email - E-mail address of the account
   * @param password - Password of the account
   * @param note - Explanation of an unlock request, or the sentinel of the administrator self-release
   * @param secondFactorCode - Code of the authenticator app or a recovery code, for an account with a second factor
   */
  login(
    email: string,
    password: string,
    note?: string,
    secondFactorCode?: string
  ): Observable<HttpResponse<ConfigurationWithLogin>> {
    const date = new Date();
    const loginRequest = { email, password, timezoneOffset: date.getTimezoneOffset(), note, secondFactorCode };
    const headers = new HttpHeaders({ 'Content-Type': 'application/json', Accept: 'application/json' });

    return this.httpClient
      .post<ConfigurationWithLogin>('/api/login', loginRequest, {
        headers,
        observe: 'response',
        context: new HttpContext().set(SKIP_AUTH_HEADERS, true)
      })
      .pipe(catchError(this.handleError.bind(this)));
  }

  requestPasswordReset(email: string): Observable<SuccessfullyChanged> {
    return this.httpClient
      .post<SuccessfullyChanged>(
        '/api/user/passwordreset',
        { email },
        {
          context: new HttpContext().set(SKIP_AUTH_HEADERS, true)
        }
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  confirmPasswordReset(token: string, passwordNew: string): Observable<SuccessfullyChanged> {
    return this.httpClient
      .post<SuccessfullyChanged>(
        '/api/user/passwordreset/confirm',
        { token, passwordNew },
        {
          context: new HttpContext().set(SKIP_AUTH_HEADERS, true)
        }
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** The sign-in methods the instance offers besides e-mail and password. */
  getLoginMethods(): Observable<LoginMethods> {
    return this.httpClient
      .get<LoginMethods>('/api/login/methods', { context: new HttpContext().set(SKIP_AUTH_HEADERS, true) })
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Starts a passkey sign-in; the options carry no e-mail address, the browser offers the passkeys of this site. */
  passkeySignInOptions(): Observable<PasskeyOptions<PublicKeyCredentialRequestOptionsJSON>> {
    return this.httpClient
      .post<PasskeyOptions<PublicKeyCredentialRequestOptionsJSON>>('/api/login/passkey/options', null, {
        context: new HttpContext().set(SKIP_AUTH_HEADERS, true)
      })
      .pipe(catchError(this.handleError.bind(this)));
  }

  /** Completes a passkey sign-in; the answer is the same as the one of the password sign-in. */
  passkeySignIn(
    challengeId: string,
    credential: PasskeyCredentialJSON
  ): Observable<HttpResponse<ConfigurationWithLogin>> {
    return this.httpClient
      .post<ConfigurationWithLogin>(
        '/api/login/passkey',
        { challengeId, credential, timezoneOffset: new Date().getTimezoneOffset() },
        { observe: 'response', context: new HttpContext().set(SKIP_AUTH_HEADERS, true) }
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  afterSuccessfulLogin(token: string, configurationWithLogin: ConfigurationWithLogin): boolean {
    this.gps.clearValues();
    const number = 1000.45;

    const responseClaim = this.parseToken(token);
    sessionStorage.setItem(
      GlobalSessionNames.UI_SHOW_MY_PROPERTY,
      JSON.stringify(configurationWithLogin.uiShowMyProperty)
    );
    sessionStorage.setItem(GlobalSessionNames.ID_TENANT, responseClaim.idTenant);
    sessionStorage.setItem(GlobalSessionNames.ID_USER, responseClaim.idUser);
    sessionStorage.setItem(GlobalSessionNames.LOCALE, responseClaim.localeStr);
    const numberFormated = number.toLocaleString(responseClaim.localeStr);
    sessionStorage.setItem(
      GlobalSessionNames.DECIMAL_SEPARATOR,
      numberFormated.substring(numberFormated.length - 3, numberFormated.length - 2)
    );
    sessionStorage.setItem(GlobalSessionNames.THOUSANDS_SEPARATOR, numberFormated.substring(1, 2));
    sessionStorage.setItem(GlobalSessionNames.ROLES, responseClaim.roles);
    sessionStorage.setItem(GlobalSessionNames.LANGUAGE, responseClaim.localeStr.slice(0, 2));
    sessionStorage.setItem(GlobalSessionNames.JWT, token);
    sessionStorage.setItem(GlobalSessionNames.USE_FEATURES, JSON.stringify(configurationWithLogin.useFeatures));
    sessionStorage.setItem(
      GlobalSessionNames.GT_NET_LOG_ENABLED,
      JSON.stringify(configurationWithLogin.gnetLogEnabled)
    );
    sessionStorage.setItem(
      GlobalSessionNames.USER_NICKNAME_VISIBLE,
      JSON.stringify(configurationWithLogin.userNicknameVisible)
    );
    sessionStorage.setItem(
      GlobalSessionNames.STANDARD_CURRENCY_PRECISIONS_AND_LIMITS,
      JSON.stringify(configurationWithLogin.standardPrecision)
    );
    sessionStorage.setItem(GlobalSessionNames.FIELD_SIZE, JSON.stringify(configurationWithLogin.fieldSize));
    sessionStorage.setItem(GlobalSessionNames.STANDARD_TIMEZONE, configurationWithLogin.standardTimeZone);
    const entityNameWithKeyNameMap = configurationWithLogin.entityNameWithKeyNameList.reduce(
      (ac, eNK) => ({ ...ac, [eNK.entityName]: eNK.keyName }),
      {}
    );
    sessionStorage.setItem(GlobalSessionNames.ENTITY_KEY_MAPPING, JSON.stringify(entityNameWithKeyNameMap));
    sessionStorage.setItem(GlobalSessionNames.MOST_PRIVILEGED_ROLE, configurationWithLogin.mostPrivilegedRole);
    sessionStorage.setItem(GlobalSessionNames.TENANT_READ_ONLY, JSON.stringify(configurationWithLogin.tenantReadOnly));
    sessionStorage.setItem(GlobalSessionNames.DEMO_ACCOUNT, JSON.stringify(configurationWithLogin.demoAccount));
    sessionStorage.setItem(GlobalSessionNames.UDF_CONFIG, JSON.stringify(configurationWithLogin.udfConfig));

    // Switch the user interface to the language of the user that just signed in. Until here the
    // application runs in the language chosen at bootstrap, where no user is known yet and
    // AppComponent could only fall back to the browser language. Without this call the user's
    // configured language would take effect at the next full page load at the earliest, and never
    // at all when the browser is set to another language.
    LoginService.setGlobalLang(this.translateService, this.optimusConfig);

    // Call application-specific handler if provided
    if (this.afterLoginHandler) {
      this.afterLoginHandler.handleAfterLogin(configurationWithLogin);
    }

    if (configurationWithLogin.releaseUpdate) {
      this.announceRelease(configurationWithLogin.releaseUpdate);
    }

    return configurationWithLogin.passwordRegexOk;
  }

  /**
   * Tells the main administrator about a newer release. Once closed, the message stays away in this browser until the
   * next release.
   *
   * @param release - The published release that is newer than the installed version
   */
  private announceRelease(release: ReleaseUpdate): void {
    if (this.userSettingsService.readSingleValue(GlobalSessionNames.DISMISSED_RELEASE) !== release.version) {
      this.messageToastService.showMessageI18nUntilDismissed(
        InfoLevelType.INFO,
        'NEW_RELEASE_AVAILABLE',
        'NEW_RELEASE_AVAILABLE_DETAIL',
        { version: release.version, installedVersion: release.installedVersion, url: release.url },
        () => this.userSettingsService.saveSingleValue(GlobalSessionNames.DISMISSED_RELEASE, release.version)
      );
    }
  }

  logout(): void {
    // The language set belongs to the application, not to the session; the login screen still needs it.
    const uiLanguages = sessionStorage.getItem(GlobalSessionNames.UI_LANGUAGES);
    sessionStorage.clear();
    if (uiLanguages) {
      sessionStorage.setItem(GlobalSessionNames.UI_LANGUAGES, uiLanguages);
    }
    this.gps.clearValues();
  }

  logoutWithLoginView() {
    this.logout();
    this.router.navigate(['/' + BaseSettings.LOGIN_KEY]);
  }

  isSignedIn(): boolean {
    return sessionStorage.getItem(GlobalSessionNames.JWT) !== null;
  }

  parseToken(token: string): any {
    const base64Url = token.split('.')[1];
    const base64 = base64Url.replace('-', '+').replace('_', '/');
    return JSON.parse(window.atob(base64));
  }

  update(user: User): Observable<User> {
    if (user.idUser == null) {
      return this.httpClient
        .post<User>(`${BaseSettings.API_ENDPOINT}${BaseSettings.USER_KEY}`, user, {
          ...this.getHeaders(),
          context: new HttpContext().set(SKIP_AUTH_HEADERS, true)
        })
        .pipe(catchError(this.handleError.bind(this)));
    }
    return this.updateEntity(user, user.idUser, BaseSettings.USER_KEY);
  }

  getOwnUser(): Observable<UserOwnProjection> {
    return this.httpClient
      .get<UserOwnProjection>(`${BaseSettings.API_ENDPOINT}${BaseSettings.USER_KEY}/own`, this.getHeaders())
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Reads the nicknames of other users. The backend answers with an empty map unless the administrator of this
   * instance has made the nickname visible (g.user.nickname.visible), or the caller is an administrator.
   *
   * @param idUsers - Ids of the users whose nickname is wanted (at most 200)
   * @returns Nicknames keyed by user id; users without an entry keep their id as display value
   */
  getNicknames(idUsers: number[]): Observable<Record<number, string>> {
    return this.httpClient
      .get<Record<number, string>>(`${BaseSettings.API_ENDPOINT}${BaseSettings.USER_KEY}/nicknames`, {
        ...this.getHeaders(),
        params: { idUsers: idUsers.join(',') }
      })
      .pipe(catchError(this.handleError.bind(this)));
  }

  updateNicknameLocale(userOwnProjection: UserOwnProjection): Observable<SuccessfullyChanged> {
    return this.httpClient
      .put<SuccessfullyChanged>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.USER_KEY}/nicknamelocale`,
        userOwnProjection,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  updatePassword(changePasswordDTO: ChangePasswordDTO): Observable<SuccessfullyChanged> {
    return this.httpClient
      .put<SuccessfullyChanged>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.USER_KEY}/password`,
        changePasswordDTO,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  getTokenVerified(token: string): Observable<string> {
    const options = {
      ...this.getHeaders(),
      responseType: 'text' as const,
      context: new HttpContext().set(SKIP_AUTH_HEADERS, true)
    };
    return this.httpClient
      .get(`${BaseSettings.API_ENDPOINT}${BaseSettings.USER_KEY}/tokenverify/${token}`, options)
      .pipe(catchError(this.handleError.bind(this)));
  }
}
