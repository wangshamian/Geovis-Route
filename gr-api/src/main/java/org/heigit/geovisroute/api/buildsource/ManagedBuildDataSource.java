package org.heigit.geovisroute.api.buildsource;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
public class ManagedBuildDataSource {
    private String id;
    private String name;
    @JsonProperty("source_version_id")
    private String sourceVersionId;
    @JsonProperty("created_at")
    private String createdAt;
    private List<String> profiles = new ArrayList<>();
    private List<BuildDataSourceProperties> sources = new ArrayList<>();
    @JsonProperty("started_at")
    private String startedAt;
    @JsonProperty("finished_at")
    private String finishedAt;

    public ManagedBuildDataSource copy() {
        ManagedBuildDataSource copy = new ManagedBuildDataSource();
        copy.setId(id);
        copy.setName(name);
        copy.setSourceVersionId(sourceVersionId);
        copy.setCreatedAt(createdAt);
        copy.setProfiles(new ArrayList<>(profiles));
        copy.setSources(new ArrayList<>(sources));
        copy.setStartedAt(startedAt);
        copy.setFinishedAt(finishedAt);
        return copy;
    }
}
