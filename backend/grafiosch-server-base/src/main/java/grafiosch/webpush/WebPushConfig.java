package grafiosch.webpush;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Beans of the Web Push mechanism. The allow-list of push service hosts is read through an {@code @Value} fallback, so
 * an application can override {@code g.webpush.allowed.hosts} in its own {@code application.properties}.
 */
@Configuration
public class WebPushConfig {

  @Bean
  WebPushEndpointPolicy webPushEndpointPolicy(
      @Value("${g.webpush.allowed.hosts:" + WebPushEndpointPolicy.DEFAULT_ALLOWED_HOSTS + "}") String allowedHosts) {
    return new WebPushEndpointPolicy(allowedHosts);
  }

  @Bean
  VapidJwt vapidJwt() {
    return new VapidJwt();
  }
}
