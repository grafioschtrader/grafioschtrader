import { TranslateService } from '@ngx-translate/core';
import { firstValueFrom } from 'rxjs';
import { GlobalSessionNames } from '../global.session.names';
import { AppHelper } from '../helper/app.helper';
import { GlobalparameterService } from '../services/globalparameter.service';

/**
 * Chooses and loads the user interface language before anything renders. Every host built on the library calls it from
 * its NLS app initializer, so the language set comes from the backend (g.languages) and no host keeps its own list.
 *
 * The steps: load the language set and keep it in the session, take the language of the session or else the browser
 * language, reduce it to an offered language (English otherwise) and load its texts.
 *
 * @param translateService - The root translation service
 * @param gps - Global parameter service used for the language set request
 * @returns A promise that resolves once the texts of the chosen language are loaded and rejects when the backend
 * cannot deliver the language set or the texts; the caller shows its bootstrap failure overlay then
 */
export async function initUiLanguage(translateService: TranslateService, gps: GlobalparameterService): Promise<void> {
  const uiLanguages = await firstValueFrom(gps.loadUiLanguages());
  sessionStorage.setItem(GlobalSessionNames.UI_LANGUAGES, JSON.stringify(uiLanguages));
  const language = AppHelper.getNonUserDefinedLanguage(
    sessionStorage.getItem(GlobalSessionNames.LANGUAGE) ?? translateService.getBrowserLang(),
    uiLanguages
  );
  await firstValueFrom(translateService.use(language));
}
