package grafioschtrader.mcp;

import java.util.Map;

import grafiosch.types.AccessTokenScope;

/**
 * The scope every tool of the MCP server needs. The scope filter of the security chain and {@link McpToolExecutor} both
 * read it here, so the HTTP answer and the tool error cannot disagree.
 *
 * <p>
 * Every tool is listed on its own. A tool name that is missing here needs {@link AccessTokenScope#WRITE_EXTERNAL}, the
 * highest level: a forgotten entry must never open a tool to a token that may do less.
 * </p>
 */
public final class McpToolScopes {

  private static final Map<String, AccessTokenScope> SCOPES = Map.ofEntries(
      Map.entry("list_portfolios", AccessTokenScope.READ), Map.entry("account_summary", AccessTokenScope.READ),
      Map.entry("holdings", AccessTokenScope.READ), Map.entry("period_performance", AccessTokenScope.READ),
      Map.entry("dividends", AccessTokenScope.READ), Map.entry("security_transactions", AccessTokenScope.READ),
      Map.entry("cashaccount_transactions", AccessTokenScope.READ), Map.entry("find_instrument", AccessTokenScope.READ),
      Map.entry("list_alerts", AccessTokenScope.READ), Map.entry("search_help", AccessTokenScope.READ),
      Map.entry("read_help", AccessTokenScope.READ), Map.entry("create_price_alert", AccessTokenScope.WRITE),
      Map.entry("create_position_alert", AccessTokenScope.WRITE),
      Map.entry("create_price_change_alert", AccessTokenScope.WRITE), Map.entry("delete_alert", AccessTokenScope.WRITE),
      Map.entry("list_generic_connectors", AccessTokenScope.READ),
      Map.entry(GTMcpImportTemplateTools.LIST_TOOL, AccessTokenScope.READ),
      Map.entry(GTMcpImportTemplateTools.GET_TOOL, AccessTokenScope.READ),
      Map.entry(GTMcpImportTemplateTools.GUIDE_TOOL, AccessTokenScope.READ),
      Map.entry(GTMcpImportTemplateTools.CHECK_TOOL, AccessTokenScope.READ),
      Map.entry(GTMcpImportTemplateTools.CREATE_TOOL, AccessTokenScope.WRITE_EXTERNAL),
      Map.entry(GTMcpImportTemplateTools.UPDATE_TOOL, AccessTokenScope.WRITE_EXTERNAL),
      Map.entry(GTMcpCalendarRuleTools.LIST_TOOL, AccessTokenScope.READ),
      Map.entry(GTMcpCalendarRuleTools.GET_TOOL, AccessTokenScope.READ),
      Map.entry(GTMcpCalendarRuleTools.GUIDE_TOOL, AccessTokenScope.READ),
      Map.entry(GTMcpCalendarRuleTools.CHECK_TOOL, AccessTokenScope.READ),
      Map.entry(GTMcpCalendarRuleTools.CREATE_TOOL, AccessTokenScope.WRITE_EXTERNAL),
      Map.entry(GTMcpCalendarRuleTools.UPDATE_TOOL, AccessTokenScope.WRITE_EXTERNAL),
      Map.entry(GTMcpConnectorTools.CHECK_TOOL, AccessTokenScope.WRITE_EXTERNAL),
      Map.entry(GTMcpConnectorTools.CREATE_TOOL, AccessTokenScope.WRITE_EXTERNAL),
      Map.entry(GTMcpConnectorTools.GET_TOOL, AccessTokenScope.WRITE_EXTERNAL),
      Map.entry(GTMcpConnectorTools.UPDATE_TOOL, AccessTokenScope.WRITE_EXTERNAL));

  private McpToolScopes() {
  }

  /**
   * The scope a tool needs.
   *
   * @param toolName the name of the tool as the client calls it
   * @return its scope, {@link AccessTokenScope#WRITE_EXTERNAL} for an unknown name
   */
  public static AccessTokenScope required(String toolName) {
    return toolName == null ? AccessTokenScope.WRITE_EXTERNAL
        : SCOPES.getOrDefault(toolName, AccessTokenScope.WRITE_EXTERNAL);
  }

  /** All tool names with their scope, for the contract test of the tool catalogue. */
  public static Map<String, AccessTokenScope> all() {
    return SCOPES;
  }
}
