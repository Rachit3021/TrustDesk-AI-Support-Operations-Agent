package com.trustdesk;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.util.TimeZone;

@SpringBootApplication
public class TrustdeskApplication {

    public static void main(String[] args) {
        // Windows reports India as "Asia/Calcutta", an old name the Postgres image rejects.
        // Running in UTC also keeps ticket date checks the same on every machine.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(TrustdeskApplication.class, args);
    }
}
