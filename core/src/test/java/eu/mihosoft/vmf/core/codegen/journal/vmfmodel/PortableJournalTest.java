/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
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
package eu.mihosoft.vmf.core.codegen.journal.vmfmodel;

import eu.mihosoft.vcollections.VMap;
import eu.mihosoft.vmf.GenerationTarget;
import eu.mihosoft.vmf.VMF;
import eu.mihosoft.vmf.core.Container;
import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.Id;
import eu.mihosoft.vmf.core.Immutable;
import eu.mihosoft.vmf.core.PortableJournal;
import eu.mihosoft.vmf.core.Refers;
import eu.mihosoft.vmf.core.io.MemoryResourceSet;
import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

@PortableJournal
interface Tree {
    @Id String getId();
    @Contains(opposite = "tree") Branch[] getChildren();
    Branch getSelected();
}

interface Branch {
    @Id String getId();
    @Container(opposite = "children") Tree getTree();
    Branch getNext();
}
interface NamedBranch extends Branch { String getName(); }
interface UnsupportedBranch extends Branch { java.time.Instant getTimestamp(); }
interface Unrelated { VMap<String, String> getData(); }

@PortableJournal
interface Playlist {
    @Contains Song[] getSongs();
    VMap<String, String> getMetadata();
}
interface Song { @Id UUID getKey(); }

@PortableJournal
interface Network {
    @Id String getId();
    @Refers(opposite = "previous") Network getNext();
    @Refers(opposite = "next") Network getPrevious();
    Set<String> getTags();
    VMap<String, String> getLabels();
}

@PortableJournal
interface Measurements {
    @Id String getId();
    VMap<Double, Integer> getOffsets();
    Set<Float> getSamples();
}

@PortableJournal
interface Selection {
    @Id String getId();
    Label getLabel();
    java.time.Instant getTimestamp();
}

@Immutable
interface Label { String getValue(); }

public class PortableJournalTest {
    private static final List<GenerationTarget> TARGETS = List.of(GenerationTarget.JAVA, GenerationTarget.CSHARP,
            GenerationTarget.TYPESCRIPT, GenerationTarget.PYTHON);

    @Test public void acceptsDerivedContainersCyclesInheritedIdsAndUnrelatedTypes() throws Exception {
        for (var target : TARGETS) {
            var output = new MemoryResourceSet();
            VMF.generate(target, output, Tree.class, Branch.class, NamedBranch.class, Unrelated.class);
            assertFalse(output.getMemSet().isEmpty());
        }
    }

    @Test public void checksRootAndChildBeforeWritingSources() {
        String message = reject(Playlist.class, Song.class);
        assertTrue(message, message.contains("Playlist needs a string @Id"));
        assertTrue(message, message.contains("Song needs a string @Id"));
        assertFalse(message, message.contains("Playlist.metadata"));
    }

    @Test public void checksPossibleSubtypes() {
        String message = reject(Tree.class, Branch.class, UnsupportedBranch.class);
        assertTrue(message, message.contains("UnsupportedBranch.timestamp needs a built-in scalar"));
    }

    @Test public void checksReferenceTargetsAndHostValues() {
        String message = reject(Selection.class, Label.class);
        assertTrue(message, message.contains("Label is immutable"));
        assertTrue(message, message.contains("Selection.timestamp needs a built-in scalar"));
    }

    @Test public void rejectsPlatformDependentMembership() {
        String message = reject(Measurements.class);
        assertTrue(message, message.contains("Measurements.offsets needs a non-floating"));
        assertTrue(message, message.contains("Measurements.samples needs non-floating"));
    }

    @Test public void acceptsMapsSetsAndReciprocalReferences() throws Exception {
        for (var target : TARGETS) {
            var output = new MemoryResourceSet();
            VMF.generate(target, output, Network.class);
            assertFalse(output.getMemSet().isEmpty());
        }
    }

    private static String reject(Class<?>... declarations) {
        String message = null;
        for (var target : TARGETS) {
            var output = new MemoryResourceSet();
            var error = assertThrows(IllegalArgumentException.class, () -> VMF.generate(target, output, declarations));
            assertTrue(output.getMemSet().isEmpty());
            if (message == null) message = error.getMessage();
            assertEquals(message, error.getMessage());
        }
        return message;
    }
}
