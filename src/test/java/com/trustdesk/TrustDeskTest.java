package com.trustdesk;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Full app against a throwaway Postgres, always with the mock AI:
 * even if TRUSTDESK_AI_PROVIDER=openrouter is set on this machine, tests never call a real model.
 * All test classes use the same settings, so Spring reuses one context (and one container).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(properties = "trustdesk.ai.provider=mock")
@Import(TestcontainersConfig.class)
public @interface TrustDeskTest {
}
