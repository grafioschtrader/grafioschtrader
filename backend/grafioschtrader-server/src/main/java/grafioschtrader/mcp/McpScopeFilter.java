package grafioschtrader.mcp;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.SequenceInputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Function;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

import grafiosch.error.SingleNativeMsgError;
import grafiosch.rest.helper.RestErrorHandler;
import grafiosch.security.AccessTokenPrincipal;
import grafiosch.types.AccessTokenScope;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Answers a call of a tool with a token whose scope does not include it with HTTP 403 and
 * {@code WWW-Authenticate: Bearer error="insufficient_scope"}, so that a client that knows the step-up authorization of
 * MCP can ask the user for the missing permission.
 *
 * <p>
 * The filter reads at most {@link #MAX_INSPECTED_BYTES} + 1 bytes of a POST body. The transport always receives the
 * whole body: the wrapper hands out the bytes read here followed by the unread rest of the original stream, through
 * {@code getInputStream} as well as {@code getReader}. A body the filter does not inspect — not a JSON object, larger
 * than the limit, another JSON-RPC method — passes unchanged; the scope check in {@link McpToolExecutor} is the
 * guarantee for those, and both read the scope of a tool from {@link McpToolScopes}.
 * </p>
 */
public class McpScopeFilter extends OncePerRequestFilter {

  /** Bodies up to this size are inspected; a tool call is a few hundred bytes. */
  static final int MAX_INSPECTED_BYTES = 64 * 1024;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final Function<AccessTokenScope, String> insufficientScopeChallenge;

  /**
   * @param insufficientScopeChallenge builds the {@code WWW-Authenticate} value of the 403 answer for the scope of the
   *                                   called tool; it follows the global parameters and is therefore asked for on every
   *                                   refusal
   */
  public McpScopeFilter(Function<AccessTokenScope, String> insufficientScopeChallenge) {
    this.insufficientScopeChallenge = insufficientScopeChallenge;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (!HttpMethod.POST.matches(request.getMethod())
        || !(request.getAttribute(AccessTokenPrincipal.REQUEST_ATTRIBUTE) instanceof AccessTokenPrincipal principal)
        || principal.scope() == AccessTokenScope.WRITE_EXTERNAL) {
      chain.doFilter(request, response);
      return;
    }
    byte[] prefix = request.getInputStream().readNBytes(MAX_INSPECTED_BYTES + 1);
    PrefixedBodyRequest wrapped = new PrefixedBodyRequest(request, prefix);
    AccessTokenScope required = prefix.length <= MAX_INSPECTED_BYTES ? requiredScope(prefix) : AccessTokenScope.READ;
    if (!principal.scope().includes(required)) {
      response.setHeader(HttpHeaders.WWW_AUTHENTICATE, insufficientScopeChallenge.apply(required));
      RestErrorHandler.createErrorResponseForServlet(response, HttpStatus.FORBIDDEN,
          new SingleNativeMsgError("The scope of the access token does not include this tool"));
      return;
    }
    chain.doFilter(wrapped, response);
  }

  /** The scope of the tool that a JSON object with method {@code tools/call} names; reading for any other body. */
  private static AccessTokenScope requiredScope(byte[] body) {
    JsonNode node;
    try {
      node = JSON.readTree(body);
    } catch (RuntimeException e) {
      return AccessTokenScope.READ;
    }
    if (node == null || !node.isObject() || !"tools/call".equals(node.path("method").asString(null))) {
      return AccessTokenScope.READ;
    }
    JsonNode name = node.path("params").path("name");
    return McpToolScopes.required(name.isString() ? name.asString() : null);
  }

  /** Replays the inspected prefix and then the unread rest of the original body. */
  static final class PrefixedBodyRequest extends HttpServletRequestWrapper {
    private final byte[] prefix;
    private ServletInputStream stream;
    private BufferedReader reader;

    PrefixedBodyRequest(HttpServletRequest request, byte[] prefix) {
      super(request);
      this.prefix = Arrays.copyOf(prefix, prefix.length);
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
      if (reader != null) {
        throw new IllegalStateException("getReader() has already been called");
      }
      if (stream == null) {
        stream = new ReplayStream(
            new SequenceInputStream(new ByteArrayInputStream(prefix), super.getRequest().getInputStream()));
      }
      return stream;
    }

    @Override
    public BufferedReader getReader() throws IOException {
      if (reader == null) {
        if (stream != null) {
          throw new IllegalStateException("getInputStream() has already been called");
        }
        String encoding = getCharacterEncoding();
        Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
        reader = new BufferedReader(new InputStreamReader(
            new SequenceInputStream(new ByteArrayInputStream(prefix), super.getRequest().getInputStream()), charset));
      }
      return reader;
    }
  }

  private static final class ReplayStream extends ServletInputStream {
    private final InputStream delegate;
    private boolean finished;

    ReplayStream(InputStream delegate) {
      this.delegate = delegate;
    }

    @Override
    public int read() throws IOException {
      int b = delegate.read();
      finished = b < 0;
      return b;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      int n = delegate.read(buffer, offset, length);
      finished = n < 0;
      return n;
    }

    @Override
    public boolean isFinished() {
      return finished;
    }

    @Override
    public boolean isReady() {
      return true;
    }

    @Override
    public void setReadListener(ReadListener readListener) {
      throw new UnsupportedOperationException("The MCP transport reads the body blocking");
    }
  }
}
