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
 *
 * If you use this software for scientific research then please cite the following publication(s):
 *
 * M. Hoffer, C. Poliwoda, & G. Wittum. (2013). Visual reflection library:
 * a framework for declarative GUI programming on the Java platform.
 * Computing and Visualization in Science, 2013, 16(4),
 * 181–192. http://doi.org/10.1007/s00791-014-0230-y
 */
package eu.mihosoft.vmf.core.codegen;

import eu.mihosoft.vmf.GenerationTarget;
import eu.mihosoft.vmf.VMF;
import eu.mihosoft.vmf.cli.GenerateModel;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class ProtobufWireTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private File source, out;
    private Path lock;

    @Before public void setup() throws Exception {
        source = temp.newFile("Shop.java");
        lock = VMF.adjacentLock(source);
        out = temp.newFolder("generated");
    }

    private void model(String declarations) throws Exception {
        Files.writeString(source.toPath(), "package demo.shop.vmfmodel;\nimport eu.mihosoft.vmf.core.*;\n" + declarations);
    }

    private String update() throws Exception {
        VMF.updateWireLock(lock, WireLock.Change.UPDATE, source);
        return Files.readString(lock);
    }

    private String schema() throws Exception {
        VMF.generate(GenerationTarget.PROTOBUF, out, source);
        return Files.readString(out.toPath().resolve("demo/shop/model.proto"));
    }

    private void rejected(String reason) {
        String error = assertThrows(IllegalArgumentException.class, this::update).getMessage();
        assertTrue(error, error.contains(reason));
    }

    @Test public void optInAndBuildsNeverModifySources() throws Exception {
        model("interface Shop { int getStock(); }");
        VMF.generate(GenerationTarget.JAVA, out, source);
        var impl = out.toPath().resolve("demo/shop/impl/ShopImpl.java");
        assertFalse(Files.readString(impl).contains("vmf:wire:tag"));
        assertTrue(assertThrows(IllegalArgumentException.class, this::schema).getMessage().contains("vmfUpdateWireLock"));
        assertFalse(Files.exists(lock));
        GenerateModel.main(new String[]{"--update-wire-lock", source.toString()});
        var initial = Files.readString(lock);
        assertEquals(initial, update());
        VMF.generate(GenerationTarget.JAVA, out, source);
        assertTrue(Files.readString(impl).contains("vmf:wire:tag"));
        model("interface Shop { int getAmount(); int getStock(); }");
        for (var target : GenerationTarget.values()) {
            String error = assertThrows(IllegalArgumentException.class, () -> VMF.generate(target, out, source)).getMessage();
            assertTrue(error, error.contains("vmfUpdateWireLock"));
        }
        assertEquals(initial, Files.readString(lock));
        assertTrue(update().contains("field.Shop 2 amount single/int32"));
        assertTrue(schema().contains("stock = 1;"));
    }

    @Test public void additionsRenamesAndRetirementsKeepPriorNumbers() throws Exception {
        model("interface Shop { @Contains Part getPart(); } interface Part { int getCode(); int getStock(); }");
        update();
        model("interface Shop { @Contains Part getPart(); } interface Part { int getAmount(); int getStock(); }");
        assertTrue(update().contains("retired field.Part 1 code"));
        model("interface Shop { @Contains Product getPart(); } "
                + "@WireTag(1) interface Product { int getAmount(); @WireTag(2) int getCount(); }");
        var text = update();
        assertTrue(text, text.contains("field.Product 2 count single/int32"));
        assertTrue(text.contains("field.Product 3 amount single/int32"));
        assertTrue(schema().contains("reserved 1;"));
        assertEquals(text, update());
        model("interface Shop { @WireTag(1) int getNewValue(); }");
        rejected("changed from");
        model("@WireTag(1) interface Product { @WireTag(1) int getCode(); }");
        rejected("retired");
    }

    @Test public void independentAdditionsKeepTheAcceptedBranchNumbers() throws Exception {
        model("interface Shop { int getStock(); }");
        String base = update();
        model("interface Shop { int getStock(); int getSold(); }");
        String accepted = update();
        assertTrue(accepted.contains("field.Shop 2 sold single/int32"));

        // An independent editor allocated the same tag for another integer.
        Files.writeString(lock, base);
        model("interface Shop { int getStock(); int getAvailable(); }");
        String other = update();
        String added = "field.Shop 2 available single/int32";
        assertTrue(other.contains(added));

        model("interface Shop { int getAvailable(); int getSold(); int getStock(); }");
        Files.writeString(lock, accepted + "\n" + added + "\n");
        rejected("duplicate tag 2");

        Files.writeString(lock, accepted);
        String merged = update();
        assertTrue(merged.contains("field.Shop 1 stock single/int32"));
        assertTrue(merged.contains("field.Shop 2 sold single/int32"));
        assertTrue(merged.contains("field.Shop 3 available single/int32"));
        assertEquals(merged, update());
    }

    @Test public void changesNeedAnExplicitPolicy() throws Exception {
        model("interface Shop { int getStock(); }");
        var original = update();
        model("interface Shop { String getStock(); }");
        rejected("single/int32 to 1 single/string");
        assertEquals(original, Files.readString(lock));
        VMF.updateWireLock(lock, WireLock.Change.RETIRE_CHANGED, source);
        var schema = schema();
        assertTrue(schema.contains("reserved 1;"));
        assertTrue(schema.contains("optional string stock = 2;"));
        model("interface Shop { String[] getStock(); }");
        rejected("--retire-changed");
        VMF.updateWireLock(lock, WireLock.Change.ALLOW_BREAKING, source);
        assertTrue(schema().contains("repeated string stock = 2;"));
        model("interface Shop { @WireNullElements String[] getStock(); }");
        rejected("nullable/string");
    }

    @Test public void inheritanceAndFirstSubtype() throws Exception {
        model("interface Item { @WireTag(21) String getName(); }");
        update();
        model("interface Item { @WireTag(21) String getName(); } interface Part extends Item { String getName(); }");
        rejected("variant");
        VMF.updateWireLock(lock, WireLock.Change.ALLOW_BREAKING, source);
        assertTrue(update().contains("field.Part 21 name"));
        model("@WireExtensible interface Item { @WireTag(21) String getName(); }");
        assertTrue(update().contains("retired type 2 Part"));
        model("@WireExtensible interface Item { @WireTag(21) String getName(); } "
                + "interface Tool extends Item { @WireTag(7) String getName(); }");
        assertTrue(update().contains("field.Tool 7 name"));
        var schema = schema();
        assertTrue(schema.contains("message ItemVariant"));
        assertTrue(schema.contains("reserved 2;"));
        assertTrue(schema.contains("tool = 3;"));
    }

    @Test public void invalidNamesPinsAndLocksAreRejected() throws Exception {
        for (int tag : new int[]{0, -1, 2040, 2047, 19000, 19999, 536870912}) {
            model("interface Shop { @WireTag(" + tag + ") int getStock(); }");
            rejected("@WireTag");
        }
        model("interface Shop { @WireTag(5) int getStock(); @WireTag(5) String getName(); }");
        rejected("claim @WireTag");
        model("interface Shop { @WireName(format=\"protobuf\", value=\"vmf_id\") String getCode(); }");
        rejected("vmf_id");
        model("interface Shop { int getPartId(); int getPartID(); }");
        rejected("part_id");
        model("@WireExtensible interface Shop {} interface ShopVariant {}");
        rejected("ShopVariant");
        assertFalse(Files.exists(lock));
        model("interface Shop { int getStock(); }");
        Files.writeString(lock, update() + "\nretired field.Shop 1 old single/string\n");
        rejected("duplicate tag");
    }

    @Test public void fileOptionsAndPresence() throws Exception {
        model("@WireName(format=\"protobuf\",value=\"Store\") interface Shop { "
                + "@WireName(\"volume-liters\") @DefaultValue(\"42\") Integer getVolumeLiters(); "
                + "@WireNullElements String[] getOptions(); }");
        update();
        GenerateModel.main(new String[]{"protobuf", out.toString(), "--proto-package", "demo.api",
                "--go-package", "example.org/store", source.toString()});
        var text = Files.readString(out.toPath().resolve("demo/api/model.proto"));
        for (var part : new String[]{"message Store", "optional int32 volume_liters", ".vmf.NullableString",
                "_vmf_cleared = 2047", "VMF default: 42", "example.org/store", "Demo.Api.Proto"}) {
            assertTrue(text, text.contains(part));
        }
    }

    @Test public void enumNumbersSurviveReordering() throws Exception {
        String model = "@ExternalType(pkgName=\"demo.shop\") @Annotation(key=\"vmf:protobuf:enum\",value=\"%s\") "
                + "interface Level {} interface Shop { Level getLevel(); }";
        model(String.format(model, "LOW,HIGH"));
        update();
        model(String.format(model, "HIGH,MEDIUM"));
        var lock = update();
        assertTrue(lock.contains("retired enum.Level 1 LOW"));
        var text = schema();
        assertTrue(text.contains("LEVEL_HIGH = 2;"));
        assertTrue(text.contains("LEVEL_MEDIUM = 3;"));
        assertTrue(text.contains("reserved 1;"));
    }
}
