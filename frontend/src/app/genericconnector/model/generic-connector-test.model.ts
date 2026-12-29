export interface GenericConnectorTestRequest {
  idGenericConnector: number;
  feedSupport: string;
  instrumentType: string;
  ticker?: string;
  fromCurrency?: string;
  toCurrency?: string;
  fromDate?: string;
  toDate?: string;
}

export interface GenericConnectorTestResult {
  success: boolean;
  errorMessage: string;
  requestUrl: string;
  httpStatus: number;
  rawResponseSnippet: string;
  parsedRows: { [key: string]: string }[];
  /** All rows read from the response; parsedRows holds only the first and the last of a long history. */
  parsedRowCount: number;
  executionTimeMs: number;
}
