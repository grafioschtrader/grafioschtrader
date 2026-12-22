package grafioschtrader.sector;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;

import grafiosch.BaseConstants;
import grafiosch.repository.UserJpaRepository;
import grafiosch.repository.UserJpaRepository.IdUserLocale;
import grafiosch.service.SendMailInternalExternalService;
import grafioschtrader.types.MessageGTComType;
import jakarta.mail.MessagingException;

/**
 * Tells the creators of funds that the issuer no longer knows the product their product link names. The messages of one
 * sector load are sent after the run, one per user in the user's language, as internal and external mail by default.
 */
@Service
public class ProductLinkNoticeSender {
  private static final Logger log = LoggerFactory.getLogger(ProductLinkNoticeSender.class);

  private final UserJpaRepository users;
  private final SendMailInternalExternalService mail;
  private final MessageSource messages;

  public ProductLinkNoticeSender(UserJpaRepository users, SendMailInternalExternalService mail,
      MessageSource messages) {
    this.users = users;
    this.mail = mail;
    this.messages = messages;
  }

  /**
   * Sends one message per recipient. A failed external mail is logged and does not stop the others; the internal
   * message is kept.
   *
   * @param notices the notices collected during one load
   */
  public void send(List<ProductLinkNotice> notices) {
    if (notices.isEmpty()) {
      return;
    }
    Map<Integer, List<ProductLinkNotice>> byUser = ProductLinkNotice.byUser(notices);
    for (IdUserLocale user : users.findIdUserAndLocaleStrByIdUsers(new ArrayList<>(byUser.keySet()))) {
      Locale locale = Locale.forLanguageTag(user.getLocaleStr());
      String subject = messages.getMessage("gt.sector.product.link.subject", null, locale);
      try {
        mail.sendMailInternAndOrExternal(BaseConstants.SYSTEM_ID_USER, user.getIdUser(), subject,
            message(byUser.get(user.getIdUser()), locale), MessageGTComType.USER_SECURITY_PRODUCT_LINK_BROKEN);
      } catch (MessagingException e) {
        log.warn("Product link notice to user {} not sent by mail: {}", user.getIdUser(), e.getMessage());
      }
    }
  }

  private String message(List<ProductLinkNotice> notices, Locale locale) {
    StringBuilder text = new StringBuilder();
    for (ProductLinkNotice notice : notices) {
      text.append(messages.getMessage("gt.sector.product.link.line",
          new Object[] { notice.name(), notice.isin() == null ? "-" : notice.isin(), notice.productLink(),
              notice.source().name(), notice.reason() == null ? "-" : notice.reason() },
          locale)).append(BaseConstants.NEW_LINE);
    }
    return text.append(BaseConstants.NEW_LINE)
        .append(messages.getMessage("gt.sector.product.link.remedy", null, locale)).toString();
  }
}
