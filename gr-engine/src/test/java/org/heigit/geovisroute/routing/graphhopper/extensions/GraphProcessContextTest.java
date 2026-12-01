package org.heigit.geovisroute.routing.graphhopper.extensions;

import com.graphhopper.reader.ReaderWay;
import com.graphhopper.util.EdgeIteratorState;
import org.heigit.geovisroute.routing.graphhopper.extensions.storages.builders.GraphStorageBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GraphProcessContextTest {

    @Test
    void shouldDisableUninitializedStorageBuilderWithoutFailingCustomRoadImport() {
        GraphStorageBuilder broken = mock(GraphStorageBuilder.class);
        when(broken.getName()).thenReturn("WayCategory");
        doThrow(new NullPointerException("storage is null"))
                .when(broken).processEdge(any(ReaderWay.class), any(EdgeIteratorState.class));

        GraphStorageBuilder healthy = mock(GraphStorageBuilder.class);
        when(healthy.getName()).thenReturn("HealthyStorage");

        GraphProcessContext context = new GraphProcessContext(List.of(broken, healthy));
        context.initArrays();
        ReaderWay way = new ReaderWay(1);
        EdgeIteratorState edge = mock(EdgeIteratorState.class);

        context.processEdge(way, edge);
        context.processEdge(way, edge);

        verify(broken, times(1)).processEdge(way, edge);
        verify(healthy, times(2)).processEdge(way, edge);
    }
}
