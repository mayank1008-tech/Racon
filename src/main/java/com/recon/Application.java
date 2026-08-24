package com.recon;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Spring Boot entry point for the Multi-Source Payment Reconciliation Agent.
 *
 * <p>This is a batch processing pipeline, not a web app — there is no web
 * starter and no server port. Running the app executes the demo
 * {@code CommandLineRunner} (see {@code demo} package) which loads the bundled
 * synthetic CSVs and prints a Hop 1 reconciliation report.
 */
@SpringBootApplication
public class Application {

    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
