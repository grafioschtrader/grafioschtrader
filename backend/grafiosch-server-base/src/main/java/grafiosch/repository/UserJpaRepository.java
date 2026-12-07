package grafiosch.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.UpdateQuery;
import grafiosch.entities.User;
import grafiosch.entities.projection.UserOwnProjection;
import grafiosch.rest.UpdateCreateJpaRepository;
import jakarta.persistence.LockModeType;

public interface UserJpaRepository
    extends JpaRepository<User, Integer>, UserJpaRepositoryCustom, UpdateCreateJpaRepository<User> {
  Optional<User> findByEmail(String username);

  /** Serializes credential changes and reset requests without merging the caller's tenant context. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT u FROM User u WHERE u.idUser = ?1")
  Optional<User> lockById(Integer idUser);

  @Modifying(clearAutomatically = true)
  @Query("UPDATE User u SET u.authVersion = u.authVersion + 1, u.version = u.version + 1 WHERE u.idUser = ?1")
  void incrementAuthVersion(Integer idUser);

  @Modifying
  @Query("UPDATE User u SET u.password = ?2 WHERE u.idUser = ?1")
  void updatePassword(Integer idUser, String hash);

  @Modifying(clearAutomatically = true)
  @Transactional
  @Query("UPDATE User u SET u.timezoneOffset = ?2, u.version = u.version + 1 WHERE u.idUser = ?1")
  void updateTimezoneOffset(Integer idUser, Integer timezoneOffset);

  /**
   * Writes the own profile settings of a user and nothing else. Unlike saving the request's user object, this never
   * writes {@code id_tenant}, which a tenant switch replaces in that object by the switched tenant, nor the roles, the
   * password or {@code auth_version}.
   *
   * @param idUser           the authenticated user
   * @param nickname         the nickname
   * @param localeStr        the validated locale
   * @param uiShowMyProperty whether the user interface shows the own-property marker
   */
  @Modifying(clearAutomatically = true)
  @Transactional
  @Query("UPDATE User u SET u.nickname = ?2, u.localeStr = ?3, u.uiShowMyProperty = ?4, u.version = u.version + 1 WHERE u.idUser = ?1")
  void updateNicknameLocale(Integer idUser, String nickname, String localeStr, boolean uiShowMyProperty);

  /**
   * Restores the settings of a demo account during its nightly reset: the language and the own-property marker of its
   * source, and both lockout counters at zero.
   *
   * @param idUser           the demo user
   * @param localeStr        the locale of the source owner
   * @param uiShowMyProperty the own-property marker of the source owner
   */
  @Modifying(clearAutomatically = true)
  @Query("UPDATE User u SET u.localeStr = ?2, u.uiShowMyProperty = ?3, u.securityBreachCount = 0, u.limitRequestExceedCount = 0, u.version = u.version + 1 WHERE u.idUser = ?1")
  void resetDemoSettings(Integer idUser, String localeStr, boolean uiShowMyProperty);

  /**
   * Gives the user a WebAuthn user handle unless one exists. Of parallel first registrations exactly one writes; every
   * caller reads the handle back afterwards with {@link #findPasskeyUserHandle(Integer)}.
   *
   * @return 1 when this call created the handle, 0 when the user had one already
   */
  @Transactional
  @Modifying
  @Query(value = "UPDATE user SET passkey_user_handle = ?2 WHERE id_user = ?1 AND passkey_user_handle IS NULL",
      nativeQuery = true)
  int setPasskeyUserHandleIfAbsent(Integer idUser, byte[] handle);

  /** The WebAuthn user handle of a user, null before the first passkey registration. */
  @Query(value = "SELECT passkey_user_handle FROM user WHERE id_user = ?1", nativeQuery = true)
  byte[] findPasskeyUserHandle(Integer idUser);

  /** The owner of a WebAuthn user handle, null for an unknown handle. */
  @Query(value = "SELECT id_user FROM user WHERE passkey_user_handle = ?1", nativeQuery = true)
  Integer findIdUserByPasskeyUserHandle(byte[] handle);

  Optional<User> findByNickname(String nickname);

  Optional<User> findByIdTenant(Integer idTenant);

  /** All writable home owners, so notification routing can reject ambiguous ownership. */
  List<User> findByIdTenantAndHomeTenantReadOnlyFalse(Integer idTenant);

  /**
   * Returns all pure read-only viewer logins co-resident on the given tenant: users whose home tenant is this tenant
   * and who are flagged read-only on it. Used to list the people a tenant owner has granted a dedicated read-only login
   * to.
   *
   * @param idTenant the tenant whose read-only viewer logins are requested
   * @return the list of read-only viewer users, possibly empty
   */
  List<User> findByIdTenantAndHomeTenantReadOnlyTrue(Integer idTenant);

  /**
   * Returns the writable owner of a tenant: the (first) user whose home tenant is this tenant and who is not flagged
   * read-only on it. Used to label a tenant by its owner's e-mail even when read-only viewer logins also reside on it.
   *
   * @param idTenant the tenant whose owner is requested
   * @return the owner user if one exists, otherwise empty
   */
  Optional<User> findFirstByIdTenantAndHomeTenantReadOnlyFalse(Integer idTenant);

  User findByIdTenantAndIdUser(Integer idTenant, Integer idUser);

  UserOwnProjection findByIdUserAndIdTenant(Integer idUser, Integer idTenant);

  List<User> findAllByOrderByIdUserAsc();

  int countByEnabled(boolean value);

  /**
   * Atomically records a security breach without merging a possibly stale or tenant-switched user. Advancing the
   * version prevents later profile saves from overwriting the counter; clearing discards any cached user snapshot.
   *
   * @param idUser user whose counter is incremented
   */
  @Transactional
  @Modifying(clearAutomatically = true)
  @Query("UPDATE User u SET u.securityBreachCount = u.securityBreachCount + 1, u.version = u.version + 1 WHERE u.idUser = ?1")
  void incrementSecurityBreachCount(Integer idUser);

  /**
   * Atomically records a request-limit violation, with the same version protection as the security-breach counter.
   *
   * @param idUser user whose counter is incremented
   */
  @Transactional
  @Modifying(clearAutomatically = true)
  @Query("UPDATE User u SET u.limitRequestExceedCount = u.limitRequestExceedCount + 1, u.version = u.version + 1 WHERE u.idUser = ?1")
  void incrementLimitRequestExceedCount(Integer idUser);

  @Query("SELECT u.idUser AS idUser, u.localeStr AS localeStr FROM User u WHERE u.idUser IN ?1")
  List<IdUserLocale> findIdUserAndLocaleStrByIdUsers(List<Integer> idUsers);

  /**
   * Reads the nicknames of the given users. Only the requested users are returned, never the whole user table.
   *
   * @param idUsers the ids of the users whose nickname is wanted
   * @return one projection per existing user
   */
  @Query("SELECT u.idUser AS idUser, u.nickname AS nickname FROM User u WHERE u.idUser IN ?1")
  List<IdUserAndNickname> findIdUserAndNicknameByIdUsers(List<Integer> idUsers);

  @UpdateQuery(value = """
      DELETE u FROM user u JOIN verificationtoken v ON u.id_user = v.id_user
      WHERE u.id_tenant IS NULL AND v.expiry_date < NOW()""", nativeQuery = true)
  void removeWithExpiredVerificationToken();

  @Query(value = "SELECT u.id_user AS idUser, u.nickname FROM user u WHERE u.id_user <> ?1", nativeQuery = true)
  List<IdUserAndNickname> getIdUserAndNicknameExcludeUser(Integer idUser);

  @Query(value = "SELECT u.* FROM user u WHERE u.email REGEXP ?1", nativeQuery = true)
  List<User> getUsersByMailPattern(String mailPattern);

  /**
   * Moves shared data from one user to another. It is assumed that shared data has a field 'created_by', whereby tables
   * beginning with "user" are excluded.
   */
  @Query(value = "CALL moveCreatedByUserToOtherUser(:fromIdUser, :toIdUser, :schemaName);", nativeQuery = true)
  Integer moveCreatedByUserToOtherUser(@Param("fromIdUser") Integer fromIdUser, @Param("toIdUser") Integer toIdUser,
      @Param("schemaName") String schemaName);

  /**
   * Fetches all users’ IDs and nicknames in the given role—except for one user.
   *
   * This projection is used when you want to list everyone in a role (e.g. to populate a UI dropdown) but exclude a
   * specific user (typically the current user).
   *
   * @param roleName      the name of the role whose members should be returned
   * @param excludeUserId the user ID to omit from the result set
   * @return a list of projections ({@link IdUserAndNickname}), each containing an enabled user’s ID and nickname
   */
  @Query(nativeQuery = true)
  List<IdUserAndNickname> getIdUserAndNicknameByRoleExcludeUser(String roleName, Integer exludeIdUser);

  /**
   * Retrieves users’ email addresses and locales *only* if they have no forwarding rule for the specified communication
   * and target types.
   *
   * This prevents sending a direct email when a mail‐forwarding setting already applies.
   *
   * @param messageComType    the communication type to check (e.g. system vs. user messages)
   * @param messageTargetType the target type to check (e.g. email vs. internal messaging)
   * @return a list of {@link EMailLocale} projections (email + locale); empty if every user has a matching forwarding
   *         rule
   */
  @Query(nativeQuery = true)
  List<EMailLocale> getEmailExcludeWhenMsgComTypeAndTargetTypeExists(Byte messageComType, Byte messageTargetType);

  public interface EMailLocale {
    String getEmail();

    String getLocale();
  }

  public interface IdUserAndNickname {
    int getIdUser();

    String getNickname();
  }

  public interface IdUserLocale {
    Integer getIdUser();

    String getLocaleStr();
  }
}
