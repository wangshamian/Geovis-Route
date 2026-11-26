package org.heigit.geovisroute.api.buildsource;

import lombok.Getter;

import java.util.ArrayList;
import java.util.List;

@Getter
public class BuildSourceValidation {
    private final boolean valid;
    private final List<Issue> warnings;
    private final List<Issue> errors;

    public BuildSourceValidation(List<Issue> warnings, List<Issue> errors) {
        this.valid = errors.isEmpty();
        this.warnings = warnings;
        this.errors = errors;
    }

    public record Issue(String sourceId, String message) {
    }
}
