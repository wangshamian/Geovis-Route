package org.heigit.geovisroute.api.buildsource;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class BuildSourceStatus {
    private String state = "IDLE";
    private String message = "尚未开始建图";
    private String startedAt;
    private String finishedAt;

    public BuildSourceStatus copy() {
        BuildSourceStatus copy = new BuildSourceStatus();
        copy.setState(state);
        copy.setMessage(message);
        copy.setStartedAt(startedAt);
        copy.setFinishedAt(finishedAt);
        return copy;
    }
}
