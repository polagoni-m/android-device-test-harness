package dev.dth.harness.trace;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Links a test (method or class) to the requirement IDs in {@code java/requirements.csv}
 * that it verifies. The trace listener records the IDs with each test's outcome, and
 * {@link TraceReport} builds the requirements trace matrix from those records.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface Requirement {
    /** One or more requirement IDs, e.g. {@code "DTH-LOG-001"}. */
    String[] value();
}
