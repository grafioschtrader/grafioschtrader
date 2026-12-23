package grafiosch.config;

import java.util.Map;

import javax.cache.CacheException;
import javax.cache.CacheManager;
import javax.cache.Caching;
import javax.cache.spi.CachingProvider;

import org.hibernate.cache.jcache.ConfigSettings;
import org.hibernate.cfg.CacheSettings;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Gives every Hibernate {@code SessionFactory} its own JSR-107 {@link CacheManager} instead of sharing the JVM-wide
 * default manager.
 *
 * <p>
 * Without an explicit {@link ConfigSettings#CACHE_MANAGER}, Hibernate's {@code JCacheRegionFactory} asks the
 * {@link CachingProvider} for the default URI and class loader, which returns one shared {@code CacheManager} for every
 * Spring {@code ApplicationContext} in the JVM. When one context closes — during JVM shutdown of a test suite that
 * caches multiple Spring contexts, or after context eviction — {@code JCacheRegionFactory.releaseFromUse()} closes that
 * shared manager and every cache in it, causing subsequent lookups in remaining contexts (such as
 * {@code ContextClosedEvent} listeners or scheduled tasks reading {@code Globalparameters}) to fail with
 * {@code IllegalStateException: Cache[...] is closed}.
 * </p>
 *
 * <p>
 * Using a dedicated delegating {@link ClassLoader} per context keys a separate manager in the provider's registry while
 * keeping the provider's default URI and configuration intact, and leaves ownership of closing the manager with
 * Hibernate's {@code JCacheRegionFactory.releaseFromUse()}.
 * </p>
 *
 * <p>
 * Its parent is the class loader of the application, never {@link CachingProvider#getDefaultClassLoader()}: the default
 * loader of Ehcache finds the application classes only when it is asked directly. As a parent it passes a request on to
 * the system class loader, which does not see the libraries inside the executable JAR, and the first entry written to
 * the second-level cache fails with a {@code ClassNotFoundException}.
 * </p>
 */
@Configuration
public class JCacheIsolationConfig {

  @Bean
  public HibernatePropertiesCustomizer isolatedJCacheManagerCustomizer() {
    return this::assignIsolatedCacheManager;
  }

  void assignIsolatedCacheManager(Map<String, Object> hibernateProperties) {
    if (Boolean.FALSE.toString()
        .equalsIgnoreCase(String.valueOf(hibernateProperties.get(CacheSettings.USE_SECOND_LEVEL_CACHE)))) {
      return;
    }
    if (hibernateProperties.containsKey(ConfigSettings.CACHE_MANAGER)
        || hibernateProperties.containsKey(ConfigSettings.CONFIG_URI)) {
      return;
    }
    Object regionFactory = hibernateProperties.get(CacheSettings.CACHE_REGION_FACTORY);
    if (regionFactory != null) {
      String factoryName = regionFactory instanceof Class<?> clazz ? clazz.getName() : regionFactory.toString();
      if (!ConfigSettings.SIMPLE_FACTORY_NAME.equals(factoryName) && !factoryName.contains("JCacheRegionFactory")) {
        return;
      }
    }

    CachingProvider provider;
    try {
      Object providerProp = hibernateProperties.get(ConfigSettings.PROVIDER);
      provider = providerProp instanceof String name && !name.isBlank() ? Caching.getCachingProvider(name)
          : Caching.getCachingProvider();
    } catch (CacheException _) {
      return;
    }

    ClassLoader isolatedClassLoader = new ClassLoader(JCacheIsolationConfig.class.getClassLoader()) {
    };
    CacheManager cacheManager = provider.getCacheManager(provider.getDefaultURI(), isolatedClassLoader);
    hibernateProperties.put(ConfigSettings.CACHE_MANAGER, cacheManager);
  }
}
