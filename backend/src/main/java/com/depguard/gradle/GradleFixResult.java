package com.depguard.gradle;

import com.depguard.fix.FixResult.Change;
import com.depguard.fix.FixResult.Leftover;
import java.util.List;

/**
 * The same as for Maven, but a Gradle project can keep its versions in up to three files.
 *
 * @param files the fixed files, identical to the originals apart from the changes listed
 */
public record GradleFixResult(
        GradleProject files, String limit, List<Change> changes, int before, List<Leftover> remaining, List<String> notices) {}
