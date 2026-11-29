package eu.mihosoft.vmf.portable.stableid.vmfmodel;

import eu.mihosoft.vmf.core.Annotation;
import eu.mihosoft.vmf.core.Container;
import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.DefaultValue;
import eu.mihosoft.vmf.core.Doc;
import eu.mihosoft.vmf.core.ExternalType;
import eu.mihosoft.vmf.core.Id;
import eu.mihosoft.vmf.core.IgnoreEquals;
import eu.mihosoft.vmf.core.IgnoreToString;
import eu.mihosoft.vmf.core.InterfaceOnly;
import eu.mihosoft.vmf.core.Length;
import eu.mihosoft.vmf.core.Multiplicity;
import eu.mihosoft.vmf.core.Pattern;
import eu.mihosoft.vmf.core.Range;
import eu.mihosoft.vmf.core.Refers;
import eu.mihosoft.vmf.core.Required;

// Stable @Id reference identities (Option B) and reserved vmf:* reflection annotations.

@ExternalType(pkgName = "java.util")
interface UUID {
}

@Doc("Root board with stable @Id and vmf:* reflection metadata.")
@Annotation(key = "vmf:wire:type", value = "board")
interface Board {
    @Id
    @Doc("Stable board identifier")
    String getId();

    @DefaultValue("\"untitled\"")
    @Length(min = 1, max = 40)
    String getTitle();

    @Range(min = "0", max = "100")
    @Required
    Integer getPriority();

    @Pattern("^[A-Z]{2}-[0-9]+$")
    @IgnoreEquals
    @IgnoreToString
    String getTag();

    @Multiplicity(lower = 0, upper = 5)
    String[] getLabels();

    @Contains(opposite = "board")
    Slot[] getSlots();

    @Contains(opposite = "board")
    Token[] getTokens();

    @Contains(opposite = "board")
    Marker[] getMarkers();

    @Refers(opposite = "activeOn")
    Slot getActiveSlot();

    Token[] getFeaturedTokens();

    Marker getHighlightedMarker();
}

@InterfaceOnly
interface Identified {
    @Id
    String getCode();
}

@Annotation(key = "vmf:wire:type", value = "slot")
interface Slot extends Identified {
    String getLabel();

    @Refers(opposite = "activeSlot")
    Board getActiveOn();

    @Container(opposite = "slots")
    Board getBoard();
}

interface Token {
    @Id
    UUID getUid();

    String getName();

    @Container(opposite = "tokens")
    Board getBoard();
}

// Type without @Id in the same model: falls back to synthetic @vmf-id without colliding with @Id values.
interface Marker {
    String getName();

    @Container(opposite = "markers")
    Board getBoard();
}
