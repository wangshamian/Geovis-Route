package org.heigit.geovisroute.api.buildsource;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
public class BuildSourceGeometryPreviewRequest {
    private List<BuildDataSourceProperties> sources = new ArrayList<>();
}
