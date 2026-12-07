package grafiosch.repository;

import grafiosch.entities.WebPushSubscription;

public interface WebPushSubscriptionJpaRepositoryCustom {

  /**
   * Validates and stores a subscription, the only way a row is written with new keys or a new name.
   *
   * @param subscription the new or changed row
   * @return the stored row
   */
  WebPushSubscription saveOnlyAttributes(WebPushSubscription subscription);
}
