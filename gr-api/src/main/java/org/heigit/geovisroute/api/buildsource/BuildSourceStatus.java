package org.heigit.geovisroute.api.buildsource;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class BuildSourceStatus {
    private String state = "IDLE";
    private String message = "尚未开始建图";
    @JsonProperty("source_version_id")
    private String sourceVersionId;
    private String startedAt;
    private String finishedAt;

    public BuildSourceStatus copy() {
        BuildSourceStatus copy = new BuildSourceStatus();
        copy.setState(state);
        copy.setMessage(message);
        copy.setSourceVersionId(sourceVersionId);
        copy.setStartedAt(startedAt);
        copy.setFinishedAt(finishedAt);
        return copy;
    }
}
