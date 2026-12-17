package grafioschtrader.ppimport;

/** Parsed export, independent of the source encoding. */
public record ImportDocument(String format, int version, PpClientData data) {
}
