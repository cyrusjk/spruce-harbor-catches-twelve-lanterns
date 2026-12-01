package com.genesys.challenge.store;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Persistence settings shared by every store implementation.
 *
 * @param type          selects the implementation, matched by each impl's {@code @ConditionalOnProperty}
 * @param initDb        run the schema script on startup
 * @param initFile      script used when {@code initDb} is true, e.g. {@code classpath:store/impl/h2/schema.sql}
 * @param loadTestData  run the seed script on startup
 * @param testDataFile  script used when {@code loadTestData} is true, e.g. {@code classpath:store/impl/h2/test_data.sql}
 */
@ConfigurationProperties("store")
public record StoreProperties(
        String type,
        boolean initDb,
        String initFile,
        boolean loadTestData,
        String testDataFile) {
}
