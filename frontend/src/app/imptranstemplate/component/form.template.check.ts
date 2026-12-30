import type { ImportTransactionPos } from '../../entities/import.transaction.pos';
import { FailedParsedTemplateState, ParsedTemplateState } from './failed.parsed.template.state';

export class FormTemplateCheck {
  pdfAsTxt: string;
  idTransactionImportPlatform: number;

  constructor(idTransactionImportPlatform: number, pdfAsTxt: string) {
    this.idTransactionImportPlatform = idTransactionImportPlatform;
    this.pdfAsTxt = pdfAsTxt;
  }
}

/** How the amount calculated by GT compares with the one printed on the document. */
export type ImportAmountStatus = 'MATCHES' | 'WITHIN_ROUNDING' | 'DIFFERENT' | 'NOT_CALCULABLE';

/** Template parsing adds result data to the submitted text and platform. */
export interface FormTemplateCheckResult extends FormTemplateCheck {
  /** Null when no template matches the document. */
  amountStatus: ImportAmountStatus | null;
  importTransactionPos: ImportTransactionPos | null;
  successParsedTemplateState: ParsedTemplateState | null;
  failedParsedTemplateStateList: FailedParsedTemplateState[] | null;
}
