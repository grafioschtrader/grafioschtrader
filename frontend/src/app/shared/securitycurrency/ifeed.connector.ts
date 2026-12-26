export interface IFeedConnector {
  id: string;
  domain: string;
  readableName: string;
  /** Whether prices of this connector may be sent to other instances over GTNet */
  gtNetSendAllowed: boolean;
  // securitycurrencyFeedSupport: Map<FeedSupport, FeedIdentifier[]>;
  securitycurrencyFeedSupport: Record<string, string[]>;
  intraDescription: string;
  description: Description;
}

export interface Description {
  historicalDescription: string;
  intraDescription: string;
}

export enum FeedSupport {
  FS_HISTORY,
  FS_INTRA,
  FS_DIVIDEND,
  FS_SPLIT
}

export interface SecuritycurrencyFeedSupport {
  [key: string]: FeedIdentifier[];
}

export enum FeedIdentifier {
  CURRENCY,
  CURRENCY_URL,
  SECURITY,
  SECURITY_URL,
  DIVIDEND,
  DIVIDEND_URL,
  SPLIT,
  SPLIT_URL
}
