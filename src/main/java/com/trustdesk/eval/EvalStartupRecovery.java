package com.trustdesk.eval;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * At startup, a run still marked "running" can't be running: the app that ran it stopped.
 * Mark it failed, so it doesn't block new runs forever (only one may be running).
 */
@Component
@Order(5)
public class EvalStartupRecovery implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(EvalStartupRecovery.class);

    private final EvalRepository repository;

    public EvalStartupRecovery(EvalRepository repository) {
        this.repository = repository;
    }

    @Override
    public void run(ApplicationArguments args) {
        int interrupted = repository.failInterrupted();
        if (interrupted > 0) {
            log.warn("Marked {} interrupted eval run(s) as failed.", interrupted);
        }
    }
}
