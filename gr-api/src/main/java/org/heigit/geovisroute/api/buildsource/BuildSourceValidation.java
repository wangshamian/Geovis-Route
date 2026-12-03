package org.heigit.geovisroute.api.buildsource;

import lombok.Getter;

import java.util.ArrayList;
import java.util.List;

@Getter
public class BuildSourceValidation {
    private final List<Issue> warnings;
    private final List<Issue> errors;

    public BuildSourceValidation(List<Issue> warnings, List<Issue> errors) {
        this.warnings = warnings == null ? new ArrayList<>() : warnings;
        this.errors = errors == null ? new ArrayList<>() : errors;
    }

    public boolean isValid() {
        return errors.isEmpty();
    }

    public record Issue(String sourceId, String message) {
    }
}
