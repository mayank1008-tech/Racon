package com.recon;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

/**
 * Spring Boot entry point for the Multi-Source Payment Reconciliation Agent.
 *
 * <p>Two ways to run it, one engine underneath:
 * <ul>
 *   <li><b>Default</b> — opens port 8080 and serves the review UI. Nothing is reconciled until
 *       a run is requested, so startup is immediate and no LLM call happens before the page
 *       loads.</li>
 *   <li><b>{@code --recon.console=true}</b> — runs the bundled batch, prints all four report
 *       sections to stdout, and exits. The original batch behaviour, unchanged.</li>
 * </ul>
 *
 * <p>Both paths call {@code ReconEngine}, which owns the phase ordering. Adding the UI added a
 * front end, not a second pipeline — the accuracy figures on screen are produced by the same
 * code that prints them to the console.
 */
@SpringBootApplication
public class Application {

    public static void main(String[] args) {
        new SpringApplicationBuilder(Application.class)
                .web(consoleMode(args) ? WebApplicationType.NONE : WebApplicationType.SERVLET)
                .run(args);
    }

    /**
     * Whether this is a console run, decided from the raw argv before the context exists.
     *
     * <p>The web application type has to be fixed at build time, which is earlier than
     * {@code @ConditionalOnProperty} or any {@code @Value} can be consulted. Reading argv here is
     * the only place the decision can be made — and it has to be made, because a console run that
     * still bound port 8080 would fail outright whenever the server was already up, which is
     * exactly when someone would reach for the console to cross-check a figure.
     */
    private static boolean consoleMode(String[] args) {
        for (String arg : args) {
            if ("--recon.console=true".equals(arg) || "--recon.console".equals(arg)) {
                return true;
            }
        }
        return Boolean.parseBoolean(System.getProperty("recon.console", "false"));
    }
}
