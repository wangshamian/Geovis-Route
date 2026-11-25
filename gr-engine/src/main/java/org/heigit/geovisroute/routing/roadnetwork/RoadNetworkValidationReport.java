package org.heigit.geovisroute.routing.roadnetwork;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * Result of validating all sources captured in one road network version.
 */
@Getter
@Setter
public class RoadNetworkValidationReport {
    private boolean valid;
    @JsonProperty("validated_at")
    private String validatedAt;
    @JsonProperty("error_count")
    private int errorCount;
    @JsonProperty("warning_count")
    private int warningCount;
    @JsonProperty("feature_count")
    private int featureCount;
    @JsonProperty("segment_count")
    private int segmentCount;
    @JsonProperty("total_length_meters")
    private double totalLengthMeters;
    private List<Issue> issues = new ArrayList<>();

    public void addIssue(String severity, String code, String source, String message) {
        Issue issue = new Issue();
        issue.setSeverity(severity);
        issue.setCode(code);
        issue.setSource(source);
        issue.setMessage(message);
        issues.add(issue);
        if ("ERROR".equals(severity)) {
            errorCount++;
        } else if ("WARNING".equals(severity)) {
            warningCount++;
        }
    }

    @Getter
    @Setter
    public static class Issue {
        private String severity;
        private String code;
        private String source;
        private String message;
    }
}
