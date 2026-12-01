package lk.dolu.docsubmit.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * CORS origins are configurable, not wide open. The bundled static frontend
 * (index.html/admin.html) is served from this same origin, so it works with
 * no allowed origins configured at all -- CORS only matters for a caller on
 * a *different* origin (e.g. if HHIMS ever calls this API directly from a
 * page served elsewhere, or embeds the form via a cross-origin fetch).
 * <p>
 * Set {@code cors.allowed-origins} (comma-separated, env var
 * CORS_ALLOWED_ORIGINS) to the real HHIMS origin(s) once known. Left empty
 * by default -- same-origin requests are never subject to CORS, so nothing
 * needs to be configured just to run the bundled form/admin page.
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final String[] allowedOrigins;

    public WebConfig(@Value("${cors.allowed-origins:}") String allowedOriginsCsv) {
        this.allowedOrigins = allowedOriginsCsv.isBlank()
                ? new String[0]
                : allowedOriginsCsv.split("\\s*,\\s*");
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (allowedOrigins.length == 0) {
            return; // no cross-origin callers configured; same-origin use is unaffected
        }
        registry.addMapping("/**")
                .allowedOrigins(allowedOrigins)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*");
    }
}
