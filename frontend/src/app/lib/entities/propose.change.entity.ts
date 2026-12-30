import { BaseID } from './base.id';
import { ProposeRequest } from './propose.request';

export class ProposeChangeEntity extends ProposeRequest implements BaseID {
  /** The record to be changed, absent when the request creates a record. */
  idEntity?: number | null;
  /** The parent of the record to be created, absent when the request changes a record. */
  idParentEntity?: number | null;
  idOwnerEntity?: number;
}
