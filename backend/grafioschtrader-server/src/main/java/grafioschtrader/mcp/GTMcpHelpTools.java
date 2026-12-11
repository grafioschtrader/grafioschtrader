package grafioschtrader.mcp;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import grafioschtrader.mcp.help.McpHelpToolService;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

/**
 * The help tools of the MCP server: they answer questions about Grafioschtrader itself from the user manual and the
 * installation and operations pages of the wiki. They return the text rather than only its address, because a client
 * cannot be relied on to open an address it got from a tool.
 *
 * <p>
 * The description of {@code search_help} has to make the model call it on its own. Without it the model answers such a
 * question from general knowledge about portfolio programs.
 * </p>
 */
@Component
@ConditionalOnProperty(prefix = "gt.use", name = "mcp", havingValue = "true")
public class GTMcpHelpTools {

  private final McpToolExecutor executor;
  private final McpHelpToolService service;

  public GTMcpHelpTools(McpToolExecutor executor, McpHelpToolService service) {
    this.executor = executor;
    this.service = service;
  }

  @McpTool(name = "search_help", description = """
      Searches the official documentation of Grafioschtrader (GT): the user manual and the installation and operations \
      pages of the wiki. Call this before answering any question about how GT works, how something is done in GT, what \
      a column, figure or message of GT means, or how GT is installed, updated, backed up or repaired; do not answer \
      such questions from general knowledge, other portfolio programs work differently. Use a few keywords rather than \
      a whole sentence. Pages about installing, updating and operating GT are most complete in English, so search them \
      with language en. Each hit carries the text of a section and its url; when truncated is true or the section is \
      not enough, call read_help. Name the url as the source in the answer. The documentation describes the newest \
      release; gtVersion is the release this instance runs, so mention it when a described function may be newer.""",
      annotations = @McpAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false))
  public CallToolResult searchHelp(
      @McpToolParam(description = "Keywords in the search language, 2 to 200 characters") String query,
      @McpToolParam(required = false, description = "de or en; default is the language of the user") String language,
      @McpToolParam(required = false, description = "Number of hits, 1 to 10, default 5") Integer limit) {
    return executor.execute("search_help", false, caller -> service.search(caller, query, language, limit));
  }

  @McpTool(name = "read_help", description = """
      Reads one page of the documentation found by search_help as plain text. Pass the url of a hit. Long pages come \
      in parts: when nextOffset is not null, call again with it.""", annotations = @McpAnnotations(readOnlyHint = true,
      destructiveHint = false, openWorldHint = false))
  public CallToolResult readHelp(@McpToolParam(description = "The url of a hit of search_help") String url,
      @McpToolParam(required = false, description = "First character, default 0") Integer offset) {
    return executor.execute("read_help", false, _ -> service.read(url, offset));
  }
}
