package probe.board.vmfmodel;

import eu.mihosoft.vcollections.VMap;
import eu.mihosoft.vmf.core.*;
import java.util.Set;

@PortableJournal
interface Board {
    @Id String getId();
    @Length(min = 1) String getTitle();
    @Contains Set<Card> getCards();
}

interface Card {
    @Id String getId();
    VMap<String, Integer> getVotes();
    VMap<Integer, String> getLabels();
    Set<String> getTags();
    @Refers(opposite = "previous") Card getNext();
    @Refers(opposite = "next") Card getPrevious();
}
