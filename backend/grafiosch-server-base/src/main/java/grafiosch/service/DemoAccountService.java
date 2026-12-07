package grafiosch.service;

import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import grafiosch.entities.User;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;

/**
 * Recognises the shared demo accounts of an instance. A demo account is an ordinary user whose e-mail address matches
 * {@code g.demo.account.pattern.de} or {@code g.demo.account.pattern.en}. Its password is public, so any number of
 * visitors use it at the same time; functions that would outlive a visitor's session or reach beyond the demo tenant
 * are therefore refused for it, and it is exempt from the permanent lockout counters.
 *
 * <p>
 * This bean is the only place that reads the two patterns. Both are compiled once and matched against the whole
 * username. The pattern {@code (?!)}, which installations without demo accounts configure, matches nothing.
 * </p>
 */
@Service
public class DemoAccountService {

  /** Language of a demo account, given by the pattern its username matches. */
  public enum DemoLanguage {
    DE, EN
  }

  private final Pattern demoDE;
  private final Pattern demoEN;

  public DemoAccountService(@Value("${g.demo.account.pattern.de}") String demoDE,
      @Value("${g.demo.account.pattern.en}") String demoEN) {
    this.demoDE = Pattern.compile(demoDE);
    this.demoEN = Pattern.compile(demoEN);
  }

  /**
   * Tells whether a username belongs to a demo account.
   *
   * @param username the e-mail address used as username, may be null
   * @return true when either pattern matches the whole username
   */
  public boolean isDemo(String username) {
    return username != null && (demoDE.matcher(username).matches() || demoEN.matcher(username).matches());
  }

  /**
   * Tells whether a user is a demo account.
   *
   * @param user the user, may be null
   * @return true when the username of the user matches either pattern
   */
  public boolean isDemo(User user) {
    return user != null && isDemo(user.getUsername());
  }

  /**
   * Refuses a function for a demo account.
   *
   * @param user the acting user
   * @throws GeneralNotTranslatedWithArgumentsException with {@code g.demo.func.not.available} for a demo account
   */
  public void assertNotDemo(User user) {
    if (isDemo(user)) {
      throw new GeneralNotTranslatedWithArgumentsException("g.demo.func.not.available", null);
    }
  }

  /**
   * Returns the configured pattern of a language, for a database pre-filter of the candidates. The pre-filter matches
   * the pattern anywhere in the address, so every candidate must still be checked with {@link #languageOf(String)}.
   *
   * @param language the language
   * @return the pattern as configured
   */
  public String patternOf(DemoLanguage language) {
    return (language == DemoLanguage.DE ? demoDE : demoEN).pattern();
  }

  /**
   * Returns the language of a demo account.
   *
   * @param username the e-mail address used as username
   * @return the language when exactly one pattern matches the whole username, otherwise empty
   */
  public Optional<DemoLanguage> languageOf(String username) {
    if (username == null) {
      return Optional.empty();
    }
    boolean de = demoDE.matcher(username).matches();
    boolean en = demoEN.matcher(username).matches();
    if (de == en) {
      return Optional.empty();
    }
    return Optional.of(de ? DemoLanguage.DE : DemoLanguage.EN);
  }
}
