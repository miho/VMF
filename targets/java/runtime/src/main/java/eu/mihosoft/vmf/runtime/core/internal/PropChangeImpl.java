/*
 * Copyright 2017-2024 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
 * Copyright 2017-2019 Goethe Center for Scientific Computing, University Frankfurt. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * If you use this software for scientific research then please cite the following publication(s):
 *
 * M. Hoffer, C. Poliwoda, & G. Wittum. (2013). Visual reflection library:
 * a framework for declarative GUI programming on the Java platform.
 * Computing and Visualization in Science, 2013, 16(4),
 * 181–192. http://doi.org/10.1007/s00791-014-0230-y
 */
/**
 * Don't rely on this API. Seriously, <b>don't</b> rely on it!
 */
package eu.mihosoft.vmf.runtime.core.internal;

import eu.mihosoft.vcollections.VListChangeEvent;
import eu.mihosoft.vmf.runtime.core.Change;
import eu.mihosoft.vmf.runtime.core.PropertyChange;
import eu.mihosoft.vmf.runtime.core.VObject;

import java.util.Objects;
import java.util.Optional;

/**
 * Don't rely on this API. Seriously, <b>don't</b> rely on it!
 *
 * Created by miho on 21.02.2017.
 *
 * @author Michael Hoffer (info@michaelhoffer.de)
 */
@Deprecated
class PropChangeImpl extends NativeChange implements ChangeInternal, PropertyChange {

    private final VObject object;
    private final String propertyName;
    private final Object oldValue;
    private final Object newValue;
    private final long timestamp;
    private final String internalChangeInfo;
    private final Object deliveryIdentity;

    PropChangeImpl(VObject object, String propertyName, Object oldValue, Object newValue) {
        this(object, propertyName, oldValue, newValue, "");
    }

    PropChangeImpl(VObject object, String propertyName, Object oldValue, Object newValue, String internalChangeInfo) {
        this(object, propertyName, oldValue, newValue, internalChangeInfo, null);
    }

    PropChangeImpl(VObject object, String propertyName, Object oldValue, Object newValue,
                   String internalChangeInfo, Object deliveryIdentity) {
        this(object, propertyName, oldValue, newValue, System.nanoTime(), internalChangeInfo, deliveryIdentity);
    }

    public PropChangeImpl(VObject object, String propertyName, Object oldValue, Object newValue, long timestamp, String internalChangeInfo) {
        this(object, propertyName, oldValue, newValue, timestamp, internalChangeInfo, null);
    }

    private PropChangeImpl(VObject object, String propertyName, Object oldValue, Object newValue, long timestamp,
                           String internalChangeInfo, Object deliveryIdentity) {
        this.object = object;
        this.propertyName = propertyName;
        this.oldValue = oldValue;
        this.newValue = newValue;

        this.timestamp = timestamp;

        this.internalChangeInfo = internalChangeInfo;
        this.deliveryIdentity = deliveryIdentity;
    }

    Object deliveryIdentity() { return deliveryIdentity; }

    @Override
    public String getInternalChangeInfo() {
        return internalChangeInfo;
    }

    public VObject object() {
        return object;
    }

    public String propertyName() {
        return propertyName;
    }

    public Object oldValue() {
        return oldValue;
    }

    public Object newValue() {
        return newValue;
    }

    @Override
    @SuppressWarnings({"deprecation", "unchecked"})
    void applyChange(VObject obj) {
        if (obj != object && (oldValue instanceof VObject || newValue instanceof VObject)) {
            throw new IllegalArgumentException("Model-valued changes require their original object. "
                    + "Use JournalRecorder and JournalReplayer to replay onto another graph.");
        }

        VObjectInternalModifiable internal = (VObjectInternalModifiable) obj;
        int propId = internal._vmf_getPropertyIdByName(propertyName);

        internal._vmf_setPropertyValueById(propId, newValue);
    }

    @Override
    @SuppressWarnings("deprecation")
    void undoChange() {
        VObjectInternalModifiable internal = (VObjectInternalModifiable) object;
        int propId = internal._vmf_getPropertyIdByName(propertyName);

        internal._vmf_setPropertyValueById(propId, oldValue);
    }

    @Override
    @SuppressWarnings({"deprecation", "unchecked"})
    public boolean isUndoable() {

        if (!(object instanceof VObjectInternalModifiable)) return false;
        VObjectInternalModifiable internal = (VObjectInternalModifiable) object;
        int propId = internal._vmf_getPropertyIdByName(propertyName);

        // A live listener can also receive a synthetic ownership notification.
        if (propId < 0) return false;
        Object currentValue = internal._vmf_getPropertyValueById(propId);
        return newValue instanceof VObject || currentValue instanceof VObject
                ? newValue == currentValue : Objects.equals(newValue, currentValue);
    }

    @Override
    public Optional<PropertyChange> propertyChange() {
        return Optional.of(this);
    }

    @Override
    public Optional<VListChangeEvent<Object>> listChange() {
        return Optional.empty();
    }

    @Override
    public ChangeType getType() {
        return ChangeType.PROPERTY;
    }

    @Override
    public long getTimestamp() {
        return timestamp;
    }
}
