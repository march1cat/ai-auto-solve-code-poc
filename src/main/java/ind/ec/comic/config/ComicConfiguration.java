package ind.ec.comic.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({ComicProperties.class, KeycloakProperties.class})
public class ComicConfiguration {}
