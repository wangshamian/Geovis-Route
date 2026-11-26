package org.heigit.geovisroute.api.buildsource;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
public class BuildSourcePlan {
    private int version = 1;
    private List<String> profiles = new ArrayList<>();
    private List<BuildDataSourceProperties> sources = new ArrayList<>();
    @JsonProperty("updated_at")
    private String updatedAt;
    private BuildSourceStatus status = new BuildSourceStatus();

    public BuildSourcePlan copy() {
        BuildSourcePlan copy = new BuildSourcePlan();
        copy.setVersion(version);
        copy.setProfiles(new ArrayList<>(profiles));
        copy.setSources(new ArrayList<>(sources));
        copy.setUpdatedAt(updatedAt);
        copy.setStatus(status == null ? new BuildSourceStatus() : status.copy());
        return copy;
    }
}
