package probe.diagram.vmfmodel;

import eu.mihosoft.vmf.core.Contains;

interface Diagram {
    @Contains Vertex[] getVertices();
    @Contains Arrow[] getArrows();
}

interface Vertex {
    String getKey();
    String getCaption();
    double getX();
    double getY();
}

interface Arrow {
    Vertex getSource();
    Vertex getTarget();
}
