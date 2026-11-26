package com.graphhopper.reader.osm;

import com.graphhopper.storage.BaseGraph;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OSMNodeDataTest {

    @Test
    void shouldAppendTowerNodesAfterExistingGraphNodes() {
        BaseGraph graph = new BaseGraph.Builder(1).create();
        graph.getNodeAccess().setNode(0, 31.2, 121.4);
        OSMNodeData nodeData = new OSMNodeData(
                graph.getNodeAccess(), graph.getDirectory(), graph.getNodes());

        nodeData.setOrUpdateNodeType(1001, OSMNodeData.JUNCTION_NODE, previous -> previous);
        nodeData.addCoordinatesIfMapped(1001, 31.3, 121.5, () -> Double.NaN);

        assertThat(graph.getNodes()).isEqualTo(2);
        assertThat(graph.getNodeAccess().getLat(0)).isEqualTo(31.2);
        assertThat(graph.getNodeAccess().getLat(1)).isEqualTo(31.3);
        assertThat(graph.getNodeAccess().getLon(1)).isEqualTo(121.5);

        nodeData.release();
        graph.close();
    }
}
