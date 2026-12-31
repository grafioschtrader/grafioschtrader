import { GenericConnectorDef } from '../../entities/generic.connector.def';

/** An instrument a peer loads through the connector it offers. */
export interface ConnectorExample {
  instrumentType: string;
  feeds: string[];
  isin?: string;
  currency?: string;
  fromCurrency?: string;
  toCurrency?: string;
  historyExtension?: string;
  intraExtension?: string;
}

/** The exchanged definition. The client shows it and sends it back unchanged; only the fields it reads are named. */
export interface ExchangedConnector {
  shortId: string;
  domainUrl: string;
  needsApiKey: boolean;
  endpoints: { feedSupport: string; instrumentType: string }[];
}

/** What the peers receive when a connector is offered. */
export interface ConnectorOfferPreview {
  state: GTNetDefinitionState;
  reason: string | null;
  fingerprint: string | null;
  connector: ExchangedConnector | null;
  endpointsNotUsed: string[];
  examples: ConnectorExample[];
  pricesMayBeSent: boolean;
  conspicuousPlaces: { path: string; value: string }[];
}

export type GTNetDefinitionState = 'OWN' | 'OFFERED' | 'FROM_PEER';

export type ConnectorOfferState =
  'NEW' | 'IDENTICAL' | 'DIFFERENT' | 'CONFLICT' | 'SHORT_ID_TAKEN' | 'NOT_COMPARABLE' | 'UNUSABLE';

export interface ConnectorOfferPeer {
  domain: string;
  pricesMayBeSent: boolean;
  examples: ConnectorExample[];
}

export interface ConnectorDifference {
  path: string;
  ownValue: string | null;
  offeredValue: string | null;
}

/** What an update affects on this installation. */
export interface ConnectorUpdateImpact {
  instruments: number;
  exhaustedHistory: number;
  exhaustedIntra: number;
  endpointsNotOffered: string[];
  extensionsNotMatching: number | null;
  patternTooSlow: boolean;
  needsNewApiKey: boolean;
  apiKeyStored: boolean;
}

export interface ConnectorOfferRow {
  shortId: string;
  state: ConnectorOfferState;
  reason: string | null;
  peers: ConnectorOfferPeer[];
  connector: ExchangedConnector | null;
  idGenericConnector: number | null;
  activated: boolean | null;
  ownFingerprint: string | null;
  differences: ConnectorDifference[];
  impact: ConnectorUpdateImpact | null;
  proposedDescription: Record<string, string> | null;
}

export interface ConnectorPeerOffers {
  peersAsked: number;
  offers: ConnectorOfferRow[];
  problems: { domain: string; code: string }[];
}

export interface ConnectorEndpointCheck {
  feedSupport: string;
  instrumentType: string;
  verdict: string;
  notCheckedReason?: string;
  usableRows?: number;
  firstDate?: string;
  lastDate?: string;
  findings: { code: string; severity: string }[];
}

export interface ConnectorCheckResult {
  verdict: string;
  endpoints: ConnectorEndpointCheck[];
}

export interface ConnectorPeerUpdateResult {
  connector: GenericConnectorDef;
  loaded: boolean;
}

/** Name and description of a connector that is taken over. */
export interface ConnectorTakeOverTexts {
  readableName: string;
  description: Record<string, string>;
}
