package grafioschtrader.mcp;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

/**
 * The alert tools of the MCP server: create a price, position or price change alert, list and delete them. Except for
 * {@code list_alerts} they need the scope {@code WRITE} ({@link McpToolScopes}); an alert changes no financial data and
 * only produces messages to the user, so it is created directly, without an approval in the GT user interface. The work
 * is done by {@link McpAlertToolService}.
 *
 * <p>
 * The descriptions are part of the contract with the model: they tell it which cases it must pass on to the user, such
 * as a price already beyond the bound, a condition already reached or a notification that will not arrive.
 * </p>
 */
@Component
@ConditionalOnProperty(prefix = "gt.use", name = "mcp", havingValue = "true")
public class GTMcpAlertTools {

  private static final String NOTIFY_ONCE = """
      true (default): notify once, then the alert switches itself off. false: notify on every occurrence, at most once \
      a day per direction""";

  private static final String REACTIVATE = """
      Only for an identical existing alert that is switched off: true arms it again. Default false""";

  private final McpToolExecutor executor;
  private final McpAlertToolService service;

  public GTMcpAlertTools(McpToolExecutor executor, McpAlertToolService service) {
    this.executor = executor;
    this.service = service;
  }

  @McpTool(name = "create_price_alert", description = """
      Requires write permission. Creates a standalone price alert on a security: the user is notified when the last \
      price crosses lowerValue downwards or upperValue upwards. Resolve the security with find_instrument first and \
      pick the listing whose currency is the currency the user named; pass that currency code. If the user named no \
      currency, use the currency of the listing you picked and tell the user which one. Thresholds are prices in the \
      security's currency, no conversion takes place. Observation starts at baselinePrice, the last price at creation. \
      The alert fires on a crossing only: if alreadyBeyond is true the price is already past the bound and no message \
      follows until it moves back and crosses again - tell the user. By default the alert notifies once and then \
      switches itself off; pass notifyOnce false only if the user asks to be notified on every crossing. A different \
      threshold is an additional alert; to change an alert, delete it with delete_alert and create the new one. An \
      identical existing alert is returned with created false and its current state; if it is switched off \
      (alertEnabled false, notifiedOnceAt shows when it last notified), tell the user and pass reactivate true only if \
      the user wants it armed again. Report the notification from notification; if delivers is false, or push is on \
      with no registered device, tell the user that no message or no push will arrive. If intradayPrices is false, the \
      price may update only at the end of the day or less often - mention lastPriceTime. There is no free message \
      text.""", annotations = @McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true,
      openWorldHint = false))
  public CallToolResult createPriceAlert(
      @McpToolParam(description = "Id of the security from find_instrument (kind security)") Integer idSecuritycurrency,
      @McpToolParam(description = "ISO currency code of the thresholds; must be the currency of the listing") String currency,
      @McpToolParam(required = false, description = "Notify when the price falls below this value") Double lowerValue,
      @McpToolParam(required = false, description = "Notify when the price rises above this value") Double upperValue,
      @McpToolParam(required = false, description = NOTIFY_ONCE) Boolean notifyOnce,
      @McpToolParam(required = false, description = REACTIVATE) Boolean reactivate) {
    return executor.execute("create_price_alert", false, caller -> service.createPriceAlert(caller,
        idSecuritycurrency, currency, lowerValue, upperValue, notifyOnce, reactivate));
  }

  @McpTool(name = "create_position_alert", description = """
      Requires write permission. Creates a standalone alert on the user's open position in one security: the user is \
      notified when the position's gain reaches gainPercentage or its loss reaches losePercentage (whole percent). The \
      percentage is the open return of the whole position across all portfolios: unrealized gain relative to the \
      remaining cost basis, in the security's currency, without dividends and realized gains, depending on the cost \
      basis method. There is no portfolio parameter; if the user names a portfolio, say that the alert measures the \
      position across all portfolios. Quote currentGainLossPercent as the current value; the holdings tool has no \
      comparable percentage. If shortPosition is true, a positive percentage is a gain in the direction of the short \
      position - say so. One alert covers one security: if the user means any of their positions, ask which security, \
      or offer one alert per position from holdings. The condition is checked on every evaluation: if alreadyReached \
      is true the next evaluation notifies if the condition still holds - tell the user. By default the alert \
      notifies once and then switches itself off; with notifyOnce false it notifies on every day the condition holds. \
      Fails if the user holds no open position. A different threshold is an additional alert; to change an alert, \
      delete it with delete_alert and create the new one. An identical existing alert is returned with created false \
      and its current state; if it is switched off, tell the user and pass reactivate true only if the user wants it \
      armed again. Report the notification from notification; if delivers is false, or push is on with no registered \
      device, tell the user. If intradayPrices is false, the price may update only at the end of the day or less \
      often - mention lastPriceTime. There is no free message text.""", annotations = @McpAnnotations(
      readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false))
  public CallToolResult createPositionAlert(
      @McpToolParam(description = "Id of the security from find_instrument or holdings") Integer idSecuritycurrency,
      @McpToolParam(required = false, description = "Whole number 1-500: notify when the position is at least this many percent up") Double gainPercentage,
      @McpToolParam(required = false, description = "Whole number 1-500: notify when the position is at least this many percent down") Double losePercentage,
      @McpToolParam(required = false, description = NOTIFY_ONCE) Boolean notifyOnce,
      @McpToolParam(required = false, description = REACTIVATE) Boolean reactivate) {
    return executor.execute("create_position_alert", false, caller -> service.createPositionAlert(caller,
        idSecuritycurrency, gainPercentage, losePercentage, notifyOnce, reactivate));
  }

  @McpTool(name = "create_price_change_alert", description = """
      Requires write permission. Creates a standalone alert on the price change of a security: the user is notified \
      when the last price is up by gainPercentage or down by losePercentage (whole percent) against the closing price \
      days calendar days ago. Use days 1 for "within a day" (compared with the previous close) and set both \
      thresholds for "gains or loses". The reference is determined anew at every evaluation and rolls forward day by \
      day; referenceDate and referenceClose are the reference at the time of this call - mention them as such. \
      Between 00:00 UTC and the end-of-day price run in the early morning the previous day's close is not loaded yet, \
      and the change is measured against the close before it. The condition is checked on every evaluation: if \
      alreadyReached is true the next evaluation notifies if the condition still holds - tell the user. By default \
      the alert notifies once and then switches itself off; with notifyOnce false it notifies on every day the \
      condition holds. A different threshold or a different number of days is an additional alert; to change an \
      alert, delete it with delete_alert and create the new one. An identical existing alert is returned with created \
      false and its current state; if it is switched off, tell the user and pass reactivate true only if the user \
      wants it armed again. Report the notification from notification; if delivers is false, or push is on with no \
      registered device, tell the user. If intradayPrices is false, the price may update only at the end of the day \
      or less often - mention lastPriceTime. There is no free message text.""", annotations = @McpAnnotations(
      readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false))
  public CallToolResult createPriceChangeAlert(
      @McpToolParam(description = "Id of the security from find_instrument") Integer idSecuritycurrency,
      @McpToolParam(description = "Whole number 1-999 of calendar days; 1 means within a day") Double days,
      @McpToolParam(required = false, description = "Whole number 1-500: notify on a rise of at least this many percent") Double gainPercentage,
      @McpToolParam(required = false, description = "Whole number 1-500: notify on a fall of at least this many percent") Double losePercentage,
      @McpToolParam(required = false, description = NOTIFY_ONCE) Boolean notifyOnce,
      @McpToolParam(required = false, description = REACTIVATE) Boolean reactivate) {
    return executor.execute("create_price_change_alert", false, caller -> service.createPriceChangeAlert(caller,
        idSecuritycurrency, days, gainPercentage, losePercentage, notifyOnce, reactivate));
  }

  @McpTool(name = "list_alerts", description = """
      Lists the user's standalone alerts of the types price, position and price_change, optionally for one security \
      or one type, in pages (limit, offset; page.nextOffset is null on the last page). Alerts inside rule-based \
      strategy hierarchies and other alert types (moving average crossing, RSI, expression) are not listed - do not \
      claim the user has no other alerts. alertEnabled false with notifiedOnceAt set means the alert has notified once \
      and switched itself off. Use the idAlgoStrategy with delete_alert. Do not call a create tool just to look at an \
      alert.""", annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false))
  public CallToolResult listAlerts(
      @McpToolParam(required = false, description = "Only the alerts of this security") Integer idSecuritycurrency,
      @McpToolParam(required = false, description = "price, position or price_change") String type,
      @McpToolParam(required = false, description = "Page size, default 50, at most 500") Integer limit,
      @McpToolParam(required = false, description = "Rows to skip, default 0") Integer offset) {
    return executor.execute("list_alerts", false,
        caller -> service.listAlerts(caller, idSecuritycurrency, type, limit, offset));
  }

  @McpTool(name = "delete_alert", description = """
      Requires write permission. Deletes one standalone alert of the types price, position or price_change of the \
      user, by the idAlgoStrategy from list_alerts or from a create tool. Any other id - an alert inside a strategy \
      hierarchy, another alert type, or an id that no longer exists - is answered with NOT_OWNED. If you repeat a \
      delete that already succeeded, NOT_OWNED only means the alert is gone; do not report it as a failure.""",
      annotations = @McpAnnotations(readOnlyHint = false, destructiveHint = true, idempotentHint = false,
          openWorldHint = false))
  public CallToolResult deleteAlert(
      @McpToolParam(description = "Id of the alert from list_alerts or a create tool") Integer idAlgoStrategy) {
    return executor.execute("delete_alert", false, caller -> service.deleteAlert(caller, idAlgoStrategy));
  }
}
