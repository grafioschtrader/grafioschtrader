package grafioschtrader.mcp.help;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.mcp.help.HelpIndexDocument.HelpIndexPage;
import grafioschtrader.mcp.help.HelpSectionExtractor.HelpSection;

/** The sections and the text of a page of the manual and of the wiki. */
class HelpSectionExtractorTest {

  private static final String HTML = """
      <p>Eine Einleitung mit <strong>Fettschrift</strong>.</p>
      <h2 id="konto">Konto<span class="btn copyanchor"><button type="button"><i></i></button></span></h2>
      <ul>
      <li>Erster Punkt</li>
      <li><p>Zweiter Punkt</p></li>
      </ul>
      <div class="box callout info"><div class="box-label"><i></i> Info</div>
        <div class="box-content"><h3 id="im-kasten">Im Kasten</h3><p>Text im Kasten</p></div></div>
      <table><thead><tr><th>Spalte</th><th>Wert</th></tr></thead>
        <tbody><tr><td>Kurs</td><td><code>12.5</code></td></tr></tbody></table>
      <h4 id="tief">Tiefe Überschrift</h4>
      <pre><code>erste Zeile
        zweite Zeile
      </code></pre>
      """;

  private static final String MARKDOWN = """
      Text davor

      ## Let's encrypt: `certbot` for [nginx](Install-nginx)
      ```bash
      ## kein Titel
      sudo certbot
      ```
      ### Danach
      Ende
      """;

  @Test
  @DisplayName("HTML is split at h2 and h3, also inside a box, and lists, tables and code keep their lines")
  void htmlSections() {
    assertThat(HelpSectionExtractor.sections(htmlPage())).containsExactly(
        new HelpSection(0, "", null, "Eine Einleitung mit Fettschrift."),
        new HelpSection(2, "konto", "Konto", "- Erster Punkt\n- Zweiter Punkt\nInfo"),
        new HelpSection(3, "im-kasten", "Im Kasten", """
            Text im Kasten
            Spalte | Wert
            Kurs | 12.5
            Tiefe Überschrift
            erste Zeile
              zweite Zeile"""));
  }

  @Test
  @DisplayName("The text of a page carries the headings of its sections")
  void htmlPageText() {
    assertThat(HelpSectionExtractor.pageText(htmlPage()))
        .startsWith("Eine Einleitung mit Fettschrift.\n\n## Konto\n- Erster Punkt\n").contains("\n\n### Im Kasten\n");
  }

  @Test
  @DisplayName("Markdown is split outside code blocks only, with the anchors GitHub gives")
  void markdownSections() {
    HelpIndexPage page = new HelpIndexPage("wiki", "https://example.com/wiki/Page", "Page", List.of("Wiki"), null, null,
        MARKDOWN);
    assertThat(HelpSectionExtractor.sections(page)).containsExactly(
        new HelpSection(0, "", null, "Text davor"), new HelpSection(2, "lets-encrypt-certbot-for-nginx",
            "Let's encrypt: certbot for nginx", "```bash\n## kein Titel\nsudo certbot\n```"),
        new HelpSection(3, "danach", "Danach", "Ende"));
    assertThat(HelpSectionExtractor.pageText(page)).isEqualTo(MARKDOWN.strip());
  }

  private static HelpIndexPage htmlPage() {
    return new HelpIndexPage("manual", "https://example.com/de/page/", "Seite", List.of(), "2026-12-01", HTML, null);
  }
}
