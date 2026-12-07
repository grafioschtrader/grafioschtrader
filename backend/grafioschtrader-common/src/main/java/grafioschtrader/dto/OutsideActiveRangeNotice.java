package grafioschtrader.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    Preview of the notice about a security traded or held outside its active range, as the first user owning the
    client with write access would receive it, in that user's language. The note of the administrator is not part of
    it; it is appended below its own heading when the notice is sent.""")
public class OutsideActiveRangeNotice {

  @Schema(description = "Subject line of the message")
  public final String subject;

  @Schema(description = "Text of the message; paragraphs and lines are separated by line feeds")
  public final String body;

  @Schema(description = "Nicknames of all users of the client who receive the notice, comma separated")
  public final String nicknames;

  public OutsideActiveRangeNotice(String subject, String body, String nicknames) {
    this.subject = subject;
    this.body = body;
    this.nicknames = nicknames;
  }
}
