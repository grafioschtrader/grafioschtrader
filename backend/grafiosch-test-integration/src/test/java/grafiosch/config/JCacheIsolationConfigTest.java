package grafiosch.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;

import javax.cache.Cache;
import javax.cache.CacheManager;
import javax.cache.configuration.MutableConfiguration;

import org.hibernate.cache.jcache.ConfigSettings;
import org.hibernate.cfg.CacheSettings;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.entities.Globalparameters;

/**
 * Verifies that {@link JCacheIsolationConfig} gives each Hibernate {@code SessionFactory} its own JSR-107
 * {@link CacheManager}, so closing one Spring test context in a JVM never closes caches belonging to another context.
 */
class JCacheIsolationConfigTest {

  private static final String CACHE_NAME = Globalparameters.class.getName();

  private final JCacheIsolationConfig config = new JCacheIsolationConfig();

  @Test
  @DisplayName("Closing one context's CacheManager leaves another context's Globalparameters cache open and isolated")
  void closingFirstCacheManagerDoesNotCloseSecond() {
    Map<String, Object> firstProps = new HashMap<>();
    Map<String, Object> secondProps = new HashMap<>();
    config.isolatedJCacheManagerCustomizer().customize(firstProps);
    config.isolatedJCacheManagerCustomizer().customize(secondProps);

    CacheManager first = (CacheManager) firstProps.get(ConfigSettings.CACHE_MANAGER);
    CacheManager second = (CacheManager) secondProps.get(ConfigSettings.CACHE_MANAGER);
    assertThat(first).isNotNull();
    assertThat(second).isNotNull().isNotSameAs(first);

    try {
      MutableConfiguration<String, String> cacheCfg = new MutableConfiguration<String, String>().setTypes(String.class,
          String.class);
      Cache<String, String> firstCache = first.createCache(CACHE_NAME, cacheCfg);
      Cache<String, String> secondCache = second.createCache(CACHE_NAME, cacheCfg);

      firstCache.put("g.gnet.use", "0");
      secondCache.put("g.gnet.use", "1");

      // Mirrors JCacheRegionFactory.releaseFromUse() when the first ApplicationContext shuts down.
      first.close();

      assertThat(first.isClosed()).isTrue();
      assertThat(second.isClosed()).isFalse();
      assertThat(secondCache.isClosed()).isFalse();
      assertThat(secondCache.get("g.gnet.use")).isEqualTo("1");
    } finally {
      if (!first.isClosed()) {
        first.close();
      }
      if (!second.isClosed()) {
        second.close();
      }
    }
  }

  @Test
  @DisplayName("Explicitly disabled L2 cache or preconfigured JCache properties are left untouched")
  void respectsExplicitHibernateCacheSettings() {
    Map<String, Object> disabled = new HashMap<>();
    disabled.put(CacheSettings.USE_SECOND_LEVEL_CACHE, false);
    config.isolatedJCacheManagerCustomizer().customize(disabled);
    assertThat(disabled).doesNotContainKey(ConfigSettings.CACHE_MANAGER);

    Map<String, Object> customUri = new HashMap<>();
    customUri.put(ConfigSettings.CONFIG_URI, "classpath:custom-ehcache.xml");
    config.isolatedJCacheManagerCustomizer().customize(customUri);
    assertThat(customUri).doesNotContainKey(ConfigSettings.CACHE_MANAGER);

    Map<String, Object> nonJCacheFactory = new HashMap<>();
    nonJCacheFactory.put(CacheSettings.CACHE_REGION_FACTORY, "org.hibernate.cache.internal.NoCachingRegionFactory");
    config.isolatedJCacheManagerCustomizer().customize(nonJCacheFactory);
    assertThat(nonJCacheFactory).doesNotContainKey(ConfigSettings.CACHE_MANAGER);
  }
}
