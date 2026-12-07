package grafiosch.dto;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.stream.Collectors;

import grafiosch.common.EnumHelper;
import grafiosch.entities.MailSettingForward;
import grafiosch.types.IMessageComType;
import grafiosch.types.MessageComType;
import grafiosch.types.MessageTargetType;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Contains the default settings and the possible configuration for MailSendForward")
public class MailSendForwardDefaultBase {

  public static final Map<IMessageComType, MailSendForwardDefaultConfig> mailSendForwardDefaultMap = new HashMap<>();
  public List<ValueKeyHtmlSelectOptions> canRedirectToUsers;
  public Map<IMessageComType, MailSendForwardDefaultConfig> mailSendForwardDefaultMapForUser;

  protected static EnumSet<MessageTargetType> intExtTargetTypeSet = EnumSet.of(MessageTargetType.INTERNAL_MAIL,
      MessageTargetType.INTERNAL_AND_EXTERNAL_MAIL);
  protected static EnumSet<MessageTargetType> standardTargetTypeSet = EnumSet.of(MessageTargetType.EXTERNAL_MAIL,
      MessageTargetType.INTERNAL_MAIL, MessageTargetType.INTERNAL_AND_EXTERNAL_MAIL);

  static {
    initialize();
  }

  public static void initialize() {
    mailSendForwardDefaultMap.put(MessageComType.USER_ADMIN_ANNOUNCEMENT,
        new MailSendForwardDefaultConfig(MessageTargetType.INTERNAL_AND_EXTERNAL_MAIL, standardTargetTypeSet, false,
            true, false, false));
    mailSendForwardDefaultMap.put(MessageComType.USER_ADMIN_PERSONAL_TO_USER,
        new MailSendForwardDefaultConfig(MessageTargetType.INTERNAL_AND_EXTERNAL_MAIL, intExtTargetTypeSet, false, true,
            false, false));
    mailSendForwardDefaultMap.put(MessageComType.MAIN_ADMIN_RELEASE_LOGOUT,
        new MailSendForwardDefaultConfig(MessageTargetType.NO_MAIL,
            EnumHelper.cloneSetAndAddEnum(standardTargetTypeSet, MessageTargetType.NO_MAIL), true, true, false, false));
  }

  public MailSendForwardDefaultBase(List<ValueKeyHtmlSelectOptions> canRedirectToUsers, boolean isAdmin) {
    this.canRedirectToUsers = canRedirectToUsers;
    this.mailSendForwardDefaultMapForUser = mailSendForwardDefaultMap.entrySet().stream()
        .filter(es -> es.getKey().getValue() < MailSettingForward.MAIN_ADMIN_BASE_VALUE
            || es.getKey().getValue() >= MailSettingForward.MAIN_ADMIN_BASE_VALUE && isAdmin)
        .collect(Collectors.toMap(Entry::getKey, Entry::getValue));
  }

  /**
   * The effective push flag of a message type for a user: the stored value of the forward setting when there is one,
   * otherwise the default of the type. A type without a default configuration is never pushed.
   *
   * @param messageComType the message type
   * @param stored         {@code push_notification} of the user's forward setting, null when no row or no value
   * @return whether messages of this type are pushed to the user's devices
   */
  public static boolean effectivePush(IMessageComType messageComType, Boolean stored) {
    MailSendForwardDefaultConfig config = mailSendForwardDefaultMap.get(messageComType);
    if (config == null || !config.pushPossible) {
      return false;
    }
    return stored == null ? config.pushDefault : stored;
  }

  public static class MailSendForwardDefaultConfig {

    @Schema(description = "Contains the default message channel.")
    public final MessageTargetType messageTargetDefaultType;

    @Schema(description = "Which message channel can be used for this type of message.")
    public final EnumSet<MessageTargetType> mttPossibleTypeSet;

    @Schema(description = "Can the message be forwarded to another user?")
    public final boolean canRedirect;

    @Schema(description = "Whether messages of this type may be sent as Web Push notification.")
    public final boolean pushPossible;

    @Schema(description = "The push flag in effect when the user's forward setting stores none.")
    public final boolean pushDefault;

    @Schema(description = """
        At least one channel must remain: NO_MAIL is accepted only while the effective push flag is true.""")
    public final boolean requiresChannel;

    public MailSendForwardDefaultConfig(MessageTargetType messageTargetType,
        EnumSet<MessageTargetType> mttPossibleTypeSet, boolean canRedirect, boolean pushPossible, boolean pushDefault,
        boolean requiresChannel) {
      this.messageTargetDefaultType = messageTargetType;
      this.mttPossibleTypeSet = mttPossibleTypeSet;
      this.canRedirect = canRedirect;
      this.pushPossible = pushPossible;
      this.pushDefault = pushDefault;
      this.requiresChannel = requiresChannel;
    }
  }
}
