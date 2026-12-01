package com.genesys.challenge;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Proves the context boots on its own; the api-doc test boots it again in another context. */
@SpringBootTest
class ChallengeApplicationTests {

	@Autowired
	private Clock clock;

	@Test
	void contextLoads() {
	}

	/** The bean itself, not only the injected copy: a null here would stop every window before it starts. */
	@Test
	void publishesTheSystemClock() {
		Clock created = new ChallengeApplication().clock();
		assertNotNull(created);
		assertTrue(Duration.between(created.instant(), Instant.now()).abs().toSeconds() < 5, "not the wall clock");
	}

	/** The application clock is the wall clock. A fixed one here would freeze every timestamp in production. */
	@Test
	void runsOnTheSystemClock() {
		Duration drift = Duration.between(clock.instant(), Instant.now()).abs();
		assertTrue(drift.toMinutes() < 1, "the injected clock is " + drift + " from now");
	}

}
