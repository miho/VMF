import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.mihosoft.vmf.jackson.VMFJacksonModule;
import eu.mihosoft.vmf.portable.stableid.Board;
import eu.mihosoft.vmf.portable.stableid.Marker;
import eu.mihosoft.vmf.portable.stableid.Token;
import eu.mihosoft.vmf.portable.wirenames.LegacyItem;
import eu.mihosoft.vmf.portable.wirenames.SpecialEntry;
import eu.mihosoft.vmf.portable.wirenames.WireCatalog;
import eu.mihosoft.vmf.portable.wirenames.WireEntry;

import java.io.IOException;
import java.util.Locale;
import java.util.UUID;

/** Compiled with each generator's own models. No XML classes are required on the JSON/YAML classpath. */
final class IdentitySnapshots {
    private static final UUID FIRST = UUID.fromString("980e13c6-84a0-49d6-821d-737269635aef");
    private static final UUID SECOND = UUID.fromString("44fd768e-5732-4c64-b937-eea3e456c76d");
    private final ObjectMapper mapper;
    private final String format;
    private final boolean xml;
    private final String typeField;
    private final String idField;

    IdentitySnapshots(ObjectMapper mapper, VMFJacksonModule module) {
        this.mapper = mapper.registerModule(module.withReferences(true).withRootTypeDiscriminator(true)
                .withTypeAlias("pinned_board", Board.class.getName())
                .withModelWireTypeAliases(WireCatalog.class));
        format = mapper.getFactory().getFormatName();
        xml = "XML".equals(format);
        typeField = xml ? "vmf-type" : "@vmf-type";
        idField = xml ? "vmf-id" : "@vmf-id";
    }

    String board(String producer) throws IOException {
        var first = Token.newBuilder().withUid(FIRST).withName("first").build();
        var second = Token.newBuilder().withUid(SECOND).withName("second").build();
        var marker = Marker.newBuilder().withName("highlight").build();
        // The marker needs a synthetic ID. The board already owns "1".
        return mapper.writeValueAsString(Board.newBuilder().withId("1").withTitle("Board " + producer)
                .withPriority(7).withTokens(first, second).withFeaturedTokens(first, first)
                .withMarkers(marker).withHighlightedMarker(marker).build());
    }

    String catalog(String producer) throws IOException {
        var special = SpecialEntry.newBuilder().withId("special-1").withLabel("alpha").withMetric(7).build();
        var regular = WireEntry.newBuilder().withId("regular-2").withLabel("beta").build();
        var legacy = LegacyItem.newBuilder().withTitle("old").build();
        return mapper.writeValueAsString(WireCatalog.newBuilder().withTitle("Catalog " + producer)
                .withExternalRef("urn:cat:1").withEntries(special, regular)
                .withFeatured(special).withLegacyItems(legacy).build());
    }

    void verify(String producer, String board, String catalog) throws IOException {
        verifyIdInputs();
        verifyBoard(producer, board);
        verifyCatalog(producer, catalog);
    }

    private void verifyIdInputs() throws IOException {
        // A transitional document may repeat the canonical ID alongside an upper-case UUID.
        var token = mapper.createObjectNode().put("uid", FIRST.toString().toUpperCase(Locale.ROOT))
                .put(idField, FIRST.toString());
        var matched = mapper.readValue(mapper.writeValueAsString(token), Token.class);
        check(FIRST.equals(matched.getUid()), "Matching explicit and declared UUIDs");
        reject(Token.class, mapper.writeValueAsString(token.put(idField, "other")), "Conflicting");
        var wrongTarget = mapper.createObjectNode().put("id", "board-1").put("highlightedMarker", "board-1");
        reject(Board.class, mapper.writeValueAsString(wrongTarget), "Wrong target type");
        if (!xml) {
            String duplicate = "JSON".equals(format)
                    ? "{\"catalog_title\":\"first\",\"catalog_title\":\"last\"}"
                    : "catalog_title: first\ncatalog_title: last\n";
            reject(WireCatalog.class, duplicate, "Duplicate field");
        }
    }

    private void verifyBoard(String producer, String board) throws IOException {
        JsonNode root = mapper.readTree(board);
        JsonNode first = items(root, "tokens").path(0);
        JsonNode marker = items(root, "markers");
        check("pinned_board".equals(root.path(typeField).asText()), "Explicit root alias");
        check(FIRST.toString().equals(first.path("uid").asText()) && !first.has(idField) && !root.has(idField)
                && FIRST.toString().equals(items(root, "featuredTokens").path(0).asText()), "UUID wire identity");
        check("2".equals((xml ? marker : marker.path(0)).path(idField).asText())
                && "2".equals(root.path("highlightedMarker").asText()), "Synthetic ID allocation");

        // Mutate the other writer's actual document. Require a mapping failure for the intended reason.
        reject(Board.class, board.replace(SECOND.toString(), "bad-uuid"), "UUID");
        reject(Board.class, board.replace(SECOND.toString(), FIRST.toString().toUpperCase(Locale.ROOT)), "Duplicate");

        // Reuse the same mapper after failed reads. The previous document must not supply any IDs.
        Board copy = mapper.readValue(board, Board.class);
        check(("Board " + producer).equals(copy.getTitle()) && "1".equals(copy.getId())
                && copy.getTokens().size() == 2 && FIRST.equals(copy.getTokens().get(0).getUid())
                && SECOND.equals(copy.getTokens().get(1).getUid()) && copy.getTokens().get(0).getBoard() == copy
                && copy.getFeaturedTokens().size() == 2 && copy.getFeaturedTokens().get(0) == copy.getTokens().get(0)
                && copy.getFeaturedTokens().get(1) == copy.getTokens().get(0)
                && copy.getHighlightedMarker() == copy.getMarkers().get(0), "Board identity and parent links");
    }

    private void verifyCatalog(String producer, String catalog) throws IOException {
        JsonNode tree = mapper.readTree(catalog);
        JsonNode entries = items(tree, "entries");
        JsonNode special = entries.path(0);
        String alias = xml ? "SpecialEntryXml" : "JSON".equals(format) ? "special_json" : "special_entry";
        String external = xml ? "external-ref" : "JSON".equals(format) ? "$ref" : "externalRef";
        check((xml ? "CatalogXml" : "catalog").equals(tree.path(typeField).asText())
                && alias.equals(special.path(typeField).asText())
                && (xml ? "EntryXml" : "entry").equals(entries.path(1).path(typeField).asText()), "Type aliases");
        check("urn:cat:1".equals(tree.path(external).asText())
                && "alpha".equals(special.path(xml ? "display-label" : "display_label").asText())
                && special.path(xml ? "metric-val" : "metric_val").asInt() == 7
                && "special-1".equals(tree.path("featured_entry").asText())
                && !special.has(idField) && tree.findValue("legacy_title") != null, "Inherited and legacy wire names");

        reject(WireCatalog.class, catalog.replace(alias, "missing_entry_type"), "missing_entry_type");
        reject(WireCatalog.class, catalog.replace(alias, "pinned_board"), "not assignable");
        // Change just one occurrence of the ID. Regardless of field order the link now has no target.
        reject(WireCatalog.class, catalog.replaceFirst("special-1", "missing-1"), "Unresolved");

        WireCatalog restored = mapper.readValue(catalog, WireCatalog.class);
        check(("Catalog " + producer).equals(restored.getTitle()) && "urn:cat:1".equals(restored.getExternalRef())
                && restored.getEntries().size() == 2 && restored.getFeatured() == restored.getEntries().get(0)
                && restored.getFeatured() instanceof SpecialEntry && restored.getFeatured().getCatalog() == restored
                && ((SpecialEntry) restored.getFeatured()).getMetric() == 7
                && "alpha".equals(restored.getFeatured().getLabel())
                && !(restored.getEntries().get(1) instanceof SpecialEntry)
                && "old".equals(restored.getLegacyItems().get(0).getTitle()), "Catalog subtype and shared reference");
    }

    private JsonNode items(JsonNode root, String field) {
        return xml ? root.path(field).path("item") : root.path(field);
    }

    private void reject(Class<?> type, String document, String reason) throws IOException {
        try {
            mapper.readValue(document, type);
        } catch (JsonMappingException failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause.getMessage() != null && cause.getMessage().contains(reason)) return;
            }
            throw new AssertionError(format + " expected a failure mentioning " + reason, failure);
        }
        throw new AssertionError(format + " accepted invalid " + type.getSimpleName() + " (" + reason + ")");
    }

    private void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(format + " " + message);
    }
}
