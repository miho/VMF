package eu.mihosoft.vmf.portable.delegation;

import eu.mihosoft.vmf.runtime.core.DelegatedBehavior;

/** Negative counts deliberately violate the query contract to exercise the guards. */
public final class ReadingBehavior implements DelegatedBehavior<Reading> {
    private Reading caller;

    @Override public void setCaller(Reading caller) {
        if (caller.getCount() == -3) caller.setCount(42);
        this.caller = caller;
    }

    public int doubled() {
        if (caller.getCount() == -1) caller.setCount(42);
        if (caller.getCount() == -2) caller.getNotes().add("invalid");
        return 2 * caller.getCount();
    }
}
