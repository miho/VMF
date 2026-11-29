/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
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
package eu.mihosoft.vmf.core.stableid.vmfmodel;

import eu.mihosoft.vmf.core.Annotation;
import eu.mihosoft.vmf.core.AnnotationInfo;
import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.DefaultValue;
import eu.mihosoft.vmf.core.Doc;
import eu.mihosoft.vmf.core.Id;
import eu.mihosoft.vmf.core.IgnoreEquals;
import eu.mihosoft.vmf.core.IgnoreToString;
import eu.mihosoft.vmf.core.InterfaceOnly;
import eu.mihosoft.vmf.core.Length;
import eu.mihosoft.vmf.core.Model;
import eu.mihosoft.vmf.core.ModelType;
import eu.mihosoft.vmf.core.Multiplicity;
import eu.mihosoft.vmf.core.Pattern;
import eu.mihosoft.vmf.core.Prop;
import eu.mihosoft.vmf.core.Range;
import eu.mihosoft.vmf.core.Required;
import eu.mihosoft.vmf.core.VMFEquals;
import eu.mihosoft.vmf.core.VmfReflectionAnnotations;
import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

@InterfaceOnly
interface StableIdentified {
    @Id
    String getCode();
}

@Doc("A valid entity with inherited @Id and explicit equality.")
@VMFEquals(VMFEquals.EqualsType.CONTAINMENT_AND_EXTERNAL)
interface StableValidEntity extends StableIdentified {
    @DefaultValue("\"unnamed\"")
    @Length(min = 1, max = 32)
    String getName();

    @Required
    @Range(min = "0", max = "10")
    Integer getScore();

    @Pattern("^[a-z]+$")
    @IgnoreEquals
    @IgnoreToString
    String getSlug();

    @Multiplicity(lower = 0, upper = 3)
    String[] getTags();
}

interface StableValidUuidEntity {
    @Id
    UUID getUid();
}

interface StablePlainEntity {
    String getName();
}

interface StableTwoDirectIds {
    @Id
    String getA();

    @Id
    String getB();
}

interface StableDuplicateInheritedId extends StableIdentified {
    @Id
    String getExtraId();
}

interface StableNonStringId {
    @Id
    int getId();
}

interface StableLongId {
    @Id
    Long getId();
}

interface StableArrayId {
    @Id
    String[] getIds();
}

interface StableSetId {
    @Id
    Set<String> getIds();
}

interface StableContainmentIdOwner {
    @Id
    @Contains
    StablePlainEntity getChild();
}

interface StableReferenceIdOwner {
    @Id
    StablePlainEntity getRef();
}

interface StableManualPropertyIdAnnotation {
    @Annotation(key = "vmf:property:id", value = "true")
    String getId();
}

@Annotation(key = "vmf:type:id-property", value = "id")
interface StableManualTypeIdAnnotation {
    String getId();
}

public class StableIdAndReflectionAnnotationsTest {

    @Test
    public void validStringUuidAndInheritedIdsProjectReflectionAnnotations() {
        Model model = Model.newInstance(
                StableIdentified.class, StableValidEntity.class, StableValidUuidEntity.class, StablePlainEntity.class);

        ModelType entity = model.resolveType("eu.mihosoft.vmf.core.stableid.StableValidEntity").orElseThrow();
        assertEquals("code", entity.getIdProperty().orElseThrow().getName());

        List<AnnotationInfo> typeAnns = entity.getReflectionAnnotations();
        assertHasAnnotation(typeAnns, VmfReflectionAnnotations.TYPE_ID_PROPERTY, "code");
        assertHasAnnotation(typeAnns, VmfReflectionAnnotations.TYPE_EQUALITY, "CONTAINMENT_AND_EXTERNAL");
        assertHasAnnotation(typeAnns, VmfReflectionAnnotations.TYPE_DOC,
                "A valid entity with inherited @Id and explicit equality.");

        Prop code = findProp(entity, "code");
        assertTrue(code.isIdProperty());
        assertHasAnnotation(code.getReflectionAnnotations(), VmfReflectionAnnotations.PROPERTY_ID, "true");

        Prop name = findProp(entity, "name");
        assertHasAnnotation(name.getReflectionAnnotations(), VmfReflectionAnnotations.PROPERTY_DEFAULT, "\"unnamed\"");
        assertHasAnnotation(name.getReflectionAnnotations(), VmfReflectionAnnotations.CONSTRAINT_LENGTH, "min=1,max=32");

        Prop score = findProp(entity, "score");
        assertHasAnnotation(score.getReflectionAnnotations(), VmfReflectionAnnotations.CONSTRAINT_REQUIRED, "true");
        assertHasAnnotation(score.getReflectionAnnotations(), VmfReflectionAnnotations.CONSTRAINT_RANGE,
                "min=0,minInclusive=true,max=10,maxInclusive=true");

        Prop slug = findProp(entity, "slug");
        assertHasAnnotation(slug.getReflectionAnnotations(), VmfReflectionAnnotations.CONSTRAINT_PATTERN, "^[a-z]+$");
        assertHasAnnotation(slug.getReflectionAnnotations(), VmfReflectionAnnotations.PROPERTY_IGNORE_EQUALS, "true");
        assertHasAnnotation(slug.getReflectionAnnotations(), VmfReflectionAnnotations.PROPERTY_IGNORE_TO_STRING, "true");

        Prop tags = findProp(entity, "tags");
        assertHasAnnotation(tags.getReflectionAnnotations(), VmfReflectionAnnotations.CONSTRAINT_MULTIPLICITY,
                "lower=0,upper=3,ordered=true,unique=false");

        ModelType uuidEntity = model.resolveType("eu.mihosoft.vmf.core.stableid.StableValidUuidEntity").orElseThrow();
        assertEquals("uid", uuidEntity.getIdProperty().orElseThrow().getName());
        assertHasAnnotation(uuidEntity.getReflectionAnnotations(), VmfReflectionAnnotations.TYPE_ID_PROPERTY, "uid");

        ModelType plain = model.resolveType("eu.mihosoft.vmf.core.stableid.StablePlainEntity").orElseThrow();
        assertFalse(plain.getIdProperty().isPresent());
        assertTrue("Plain type must not emit spurious reserved annotations",
                plain.getReflectionAnnotations().isEmpty());
    }

    @Test
    public void rejectsMultipleDirectIds() {
        assertModelRejected(StableTwoDirectIds.class);
    }

    @Test
    public void rejectsMultipleInheritedIds() {
        assertModelRejected(StableIdentified.class, StableDuplicateInheritedId.class);
    }

    @Test
    public void rejectsPrimitiveIntId() {
        assertModelRejected(StableNonStringId.class);
    }

    @Test
    public void rejectsBoxedLongId() {
        assertModelRejected(StableLongId.class);
    }

    @Test
    public void rejectsArrayId() {
        assertModelRejected(StableArrayId.class);
    }

    @Test
    public void rejectsSetId() {
        assertModelRejected(StableSetId.class);
    }

    @Test
    public void rejectsContainmentId() {
        assertModelRejected(StablePlainEntity.class, StableContainmentIdOwner.class);
    }

    @Test
    public void rejectsReferenceId() {
        assertModelRejected(StablePlainEntity.class, StableReferenceIdOwner.class);
    }

    @Test
    public void rejectsManualReservedPropertyIdAnnotation() {
        assertModelRejected(StableManualPropertyIdAnnotation.class);
    }

    @Test
    public void rejectsManualReservedTypeIdAnnotation() {
        assertModelRejected(StableManualTypeIdAnnotation.class);
    }

    private static void assertModelRejected(Class<?>... declarations) {
        try {
            Model.newInstance(declarations);
            fail("Expected invalid @Id model to be rejected");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    private static Prop findProp(ModelType type, String name) {
        return type.getImplementation().getProperties().stream()
                .filter(p -> name.equals(p.getName()))
                .findFirst()
                .orElseThrow();
    }

    private static void assertHasAnnotation(List<AnnotationInfo> list, String key, String value) {
        assertTrue("Expected " + key + "=" + value + " in " + list,
                list.stream().anyMatch(a -> key.equals(a.getKey()) && value.equals(a.getValue())));
    }
}
