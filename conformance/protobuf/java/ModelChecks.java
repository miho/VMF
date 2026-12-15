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
package eu.mihosoft.vmf.protobuf.checks;

import com.fasterxml.jackson.databind.ObjectMapper;
import eu.mihosoft.vmf.portable.collections.*;
import eu.mihosoft.vmf.portable.externals.*;
import eu.mihosoft.vmf.portable.scalars.NullableSamples;
import eu.mihosoft.vmf.portable.scalars.Scalars;
import eu.mihosoft.vmf.portable.stableid.*;
import eu.mihosoft.vmf.portable.values.WithDefaultValues;
import eu.mihosoft.vmf.protobuf.JacksonValueCodec;
import eu.mihosoft.vmf.protobuf.VMFProtobuf;

import java.util.*;

import static eu.mihosoft.vmf.protobuf.checks.DifferentialChecks.*;
import static eu.mihosoft.vmf.protobuf.checks.InteropChecks.*;

/** Checks the native graph after decoding, including VMF's managed collection behavior. */
final class ModelChecks {
    static void run() {
        var scalars = codec(Scalars.type());
        var data = Scalars.newBuilder().withSingle(-0.0f).withTiny(Byte.MIN_VALUE).withSmall(Short.MAX_VALUE)
                .withLetter('\udfff').withSmalls(Short.MIN_VALUE, (short) 0).withSingles(Float.NaN, Float.NEGATIVE_INFINITY)
                .withLetters('A', '\uffff').build();
        var copy = scalars.read(Scalars.class, scalars.write(data));
        check(copy.getTiny() == Byte.MIN_VALUE && copy.getSmall() == Short.MAX_VALUE
                && copy.getLetter() == '\udfff' && Float.compare(copy.getSingle(), -0.0f) == 0
                && copy.getSmalls().equals(data.getSmalls()) && copy.getLetters().equals(data.getLetters())
                && copy.getSingles().equals(data.getSingles()), "narrow scalars");
        var samples = NullableSamples.newBuilder().withSamples(0, null, -1).withLabels(null, "", "λ").build();
        var decoded = scalars.read(NullableSamples.class, scalars.write(samples));
        check(decoded.getLabels().equals(samples.getLabels()) && decoded.getSamples().equals(samples.getSamples()),
                "nullable elements");

        var values = codec(WithDefaultValues.type());
        var absent = values.read(WithDefaultValues.class, new byte[0]);
        check(absent.getAnswer() == 42 && "my name".equals(absent.getName()) && absent.isVisible(), "defaults");
        absent.setName(null);
        check(values.read(WithDefaultValues.class, values.write(absent)).getName() == null, "cleared default");
        reject(() -> values.read(WithDefaultValues.class, hex("1200fa7f0102")), "present and cleared");

        var collections = codec(Catalog.type());
        var presets = Presets.newInstance();
        presets.getLimits().clear();
        presets.getPorts().clear();
        presets.getStages().clear();
        presets.getTags().clear();
        var empty = collections.read(Presets.class, collections.write(presets));
        check(empty.getLimits().isEmpty() && empty.getPorts().isEmpty() && empty.getTags().isEmpty()
                && empty.getStages().isEmpty(), "empty collections replace defaults");
        var item = Item.newBuilder().withSku("ABC").build();
        var c = Catalog.newBuilder().withItems(item).withBindings(Binding.newBuilder().withTarget(item).build())
                .withSettings(Settings.newBuilder().withSwitches(Map.of("a", true)).build()).build();
        c.getCodes().add(-42);
        c.getPorts().put("http", 80);
        c.getLabels().put(0, null);
        c.getLabels().put(-1, "minus");
        var restored = collections.read(Catalog.class, collections.write(c));
        var target = restored.getItems().get(0);
        check(target.getCatalog() == restored && restored.getBindings().get(0).getTarget() == target,
                "reference key and inverse containment");
        check(c.getCodes().equals(restored.getCodes()) && restored.getSettings().getSwitches().get("a")
                && new ArrayList<>(restored.getLabels().keySet()).equals(List.of(0, -1))
                && restored.getLabels().get(0) == null && restored.getPorts().get("http") == 80, "ordered map");
        reject(() -> collections.read(Catalog.class, hex("12020101")), "duplicate set member");
        reject(() -> collections.read(Catalog.class, hex("2202080022020800")), "duplicate map key");
        reject(() -> collections.read(Catalog.class, hex("2200")), "missing map key");

        var stable = codec(Board.type());
        var slot = Slot.newBuilder().withCode("1").build();
        var token = Token.newBuilder().withUid(UUID.fromString("29e1d406-39e7-479c-9a7a-f728f125e203")).build();
        var marker = Marker.newInstance();
        var board = Board.newBuilder().withId("b").withSlots(slot).withTokens(token).withMarkers(marker)
                .withActiveSlot(slot).withFeaturedTokens(token, token).withHighlightedMarker(marker).build();
        var loaded = stable.read(Board.class, stable.write(board));
        check(loaded.getActiveSlot() == loaded.getSlots().get(0) && loaded.getActiveSlot().getActiveOn() == loaded
                && loaded.getActiveSlot().getBoard() == loaded && loaded.getTokens().get(0) == loaded.getFeaturedTokens().get(1)
                && loaded.getTokens().get(0).getUid().equals(token.getUid())
                && loaded.getHighlightedMarker() == loaded.getMarkers().get(0), "declared IDs, synthetic IDs and opposites");
        reject(() -> stable.withReferences(VMFProtobuf.References.REJECT).write(board), "references");
        var plain = stable.withReferences(VMFProtobuf.References.OMIT);
        check(stable.read(Board.class, plain.write(board)).getActiveSlot() == null, "omit references");
        slot.setCode("b");
        reject(() -> stable.write(board), "duplicate ID");
        slot.setCode(null);
        reject(() -> stable.write(board), "missing ID");

        var external = codec(Sensor.type());
        var sensor = Sensor.newInstance();
        sensor.setLevel(Level.HIGH);
        sensor.setThreshold(null);
        sensor.getHistory().addAll(List.of(Level.HIGH, Level.LOW));
        sensor.setPayload(Map.of("values", Arrays.asList(null, "a", Long.MIN_VALUE, true, 1.5)));
        sensor.setRange(new Distance(1.25));
        reject(() -> external.write(sensor), "missing external codec");
        var adapter = external.withCodec(Distance.class, new JacksonValueCodec<>(new ObjectMapper(), Distance.class));
        var reading = adapter.read(Sensor.class, adapter.write(sensor));
        check(reading.getLevel() == Level.HIGH && reading.getThreshold() == null
                && reading.getHistory().equals(sensor.getHistory()) && reading.getPayload().equals(sensor.getPayload())
                && reading.getRange().equals(sensor.getRange()), "enum, vmf.Value and optional Jackson bridge");
        reject(() -> external.read(Sensor.class, hex("1800")), "unspecified enum");
        reject(() -> external.read(Sensor.class, hex("1804")), "unknown enum");
        System.out.println("Protobuf verified defaults, scalars, collections, graph identity, enums and external codecs.");
    }
}
