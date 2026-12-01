package com.genesys.challenge;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

import java.time.Clock;

@SpringBootApplication
@ConfigurationPropertiesScan
public class ChallengeApplication {

	static void main(String[] args) {
		SpringApplication.run(ChallengeApplication.class, args);
	}

	/**
	 * One source of "now". {@link com.genesys.challenge.api.MeasurementController} requires a
	 * {@code Clock} and Boot autoconfigures none, so this is the only candidate: the future bound on
	 * {@code recorded_at} and the default aggregate window move together under a test.
	 * <p>
	 * UTC, not the system zone. A test passes {@code Clock.fixed} to the controller
	 * (MeasurementControllerTests) or replaces this bean with {@code @MockitoBean Clock}.
	 */
	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

}
