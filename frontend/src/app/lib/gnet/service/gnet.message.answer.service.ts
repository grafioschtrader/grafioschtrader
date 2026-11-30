import { Service } from '@angular/core';
import { AuthServiceWithLogout } from '../../login/service/base.auth.service.with.logout';
import { GNetMessageAnswer } from '../model/gnet.message.answer';
import { ServiceEntityUpdate } from '../../edit/service.entity.update';
import { DeleteService } from '../../datashowbase/delete.service';
import { Observable } from 'rxjs/internal/Observable';
import { catchError } from 'rxjs/operators';
import { BaseSettings } from '../../base.settings';

/**
 * Service for managing GNetMessageAnswer entities via REST API.
 */
@Service()
export class GNetMessageAnswerService
  extends AuthServiceWithLogout<GNetMessageAnswer>
  implements ServiceEntityUpdate<GNetMessageAnswer>, DeleteService
{
  /**
   * Retrieves all GNetMessageAnswer entities from the server.
   */
  getAllGNetMessageAnswers(): Observable<GNetMessageAnswer[]> {
    return this.httpClient
      .get<GNetMessageAnswer[]>(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_MESSAGE_ANSWER_KEY}`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }

  /**
   * Creates or updates a GNetMessageAnswer entity.
   */
  update(gnetMessageAnswer: GNetMessageAnswer): Observable<GNetMessageAnswer> {
    return this.updateEntity(
      gnetMessageAnswer,
      gnetMessageAnswer.idGNetMessageAnswer,
      BaseSettings.GT_NET_MESSAGE_ANSWER_KEY
    );
  }

  /**
   * Deletes a GNetMessageAnswer entity by ID.
   */
  deleteEntity(idGNetMessageAnswer: number): Observable<any> {
    return this.httpClient
      .delete(
        `${BaseSettings.API_ENDPOINT}${BaseSettings.GT_NET_MESSAGE_ANSWER_KEY}/${idGNetMessageAnswer}`,
        this.getHeaders()
      )
      .pipe(catchError(this.handleError.bind(this)));
  }
}
