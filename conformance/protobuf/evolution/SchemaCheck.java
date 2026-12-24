import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import eu.mihosoft.vmf.jackson.VMFJsonSchemaGenerator;
import probe.plant.Panel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Generate once on the JVM and validate actual documents from every runtime. */
public final class SchemaCheck {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonSchemaFactory DRAFT_07 = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7);

    private static JsonNode check(JsonSchema schema, String file) throws IOException {
        JsonNode node = JSON.readTree(Path.of(file).toFile());
        var errors = schema.validate(node);
        if (!errors.isEmpty()) throw new AssertionError(file + " " + errors);
        return node;
    }

    private static void reject(JsonSchema schema, JsonNode node) {
        if (schema.validate(node).isEmpty()) throw new AssertionError("Invalid document accepted " + node);
    }

    public static void main(String[] args) throws IOException {
        if (args[0].equals("--segments")) {
            var schema = DRAFT_07.getSchema(Files.readString(Path.of(args[1])));
            for (int i = 2; i < args.length; i++) check(schema, args[i]);
            return;
        }
        var schema = VMFJsonSchemaGenerator.newInstance().withModelWireTypeAliases(Panel.class)
                .withReferences(true).generateSchemaAsString(Panel.class);
        Files.writeString(Path.of(args[0]), schema);
        var snapshots = DRAFT_07.getSchema(schema);
        var journals = DRAFT_07.getSchema(Files.readString(Path.of(args[1])));
        var archive = check(journals, args[2]);
        check(journals, args[3]);
        for (int i = 4; i < args.length; i++) {
            var model = check(snapshots, args[i]);
            var gauge = (ObjectNode) model.at("/gauges/0");
            if (gauge.path("level_mm").asDouble() != 3.45) throw new AssertionError(args[i]);
            gauge.put("level_mm", "wrong type");
            reject(snapshots, model);
        }
        var first = (ObjectNode) archive.at("/transactions/0/operations/0");
        first.put("kind", "SET"); // List indices are illegal on a scalar edit.
        reject(journals, archive);
        first.put("kind", "LIST_ADD");
        ((ObjectNode) first.at("/created/0/properties/reading/0")).put("text", "3.45");
        reject(journals, archive);
    }
}
