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
 */
package eu.mihosoft.vmf.runtime.core.internal;

import eu.mihosoft.vcollections.VCollectionPreparation;
import eu.mihosoft.vcollections.VMap;
import eu.mihosoft.vcollections.VMapChangeEvent;
import eu.mihosoft.vcollections.VMapChangeListener;
import eu.mihosoft.vcollections.VSet;
import eu.mihosoft.vcollections.VSetChangeEvent;
import vjavax.observer.Subscription;

import java.util.Optional;
import java.util.function.Consumer;

/** Prepares journal changes before public map and set callbacks. */
final class MembershipPreparation {
    private MembershipPreparation() {}

    static <K, V> Optional<Subscription> observe(VMap<K, V> map, VMapChangeListener<K, V> listener) {
        if (map instanceof ModelMap) return Optional.of(((ModelMap<K, V>) map).events.prepare(listener::onChange));
        return VCollectionPreparation.observe(map, listener);
    }

    static <E> Optional<Subscription> observe(VSet<E> set, Consumer<? super VSetChangeEvent<E>> listener) {
        if (set instanceof ModelSet) return Optional.of(((ModelSet<E>) set).events.prepare(listener::accept));
        return VCollectionPreparation.observe(set, listener);
    }

    static <K, V> Subscription relay(VMap<K, V> map, Consumer<VMapChangeEvent<K, V>> listener) {
        if (map instanceof ModelMap) return ((ModelMap<K, V>) map).events.add(null, listener);
        return map.addChangeListener(listener::accept);
    }

    static <E> Subscription relay(VSet<E> set, Consumer<VSetChangeEvent<E>> listener) {
        if (set instanceof ModelSet) return ((ModelSet<E>) set).events.add(null, listener);
        return set.addChangeListener(listener);
    }
}
