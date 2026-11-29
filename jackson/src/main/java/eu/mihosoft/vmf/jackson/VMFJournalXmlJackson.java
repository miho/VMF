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
package eu.mihosoft.vmf.jackson;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonStreamContext;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.xml.deser.FromXmlParser;
import com.fasterxml.jackson.dataformat.xml.ser.ToXmlGenerator;
import eu.mihosoft.vmf.runtime.core.journal.ChangeJournal;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;

/**
 * Optional Jackson XML adapter ({@code jackson-dataformat-xml}) that encodes and decodes
 * {@link ChangeJournal} in the exact canonical {@link VMFJournalXml} wire grammar.
 *
 * <p>Loaded lazily by {@link VMFJacksonModule} only when an XML generator/parser is active so
 * {@code jackson-dataformat-xml} stays an optional dependency at runtime.</p>
 */
final class VMFJournalXmlJackson {
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private VMFJournalXmlJackson() {
    }

    static void write(ObjectNode envelope, JsonGenerator generator) throws IOException {
        ToXmlGenerator xml = (ToXmlGenerator) generator;
        xml.writeStartObject();
        Iterator<Map.Entry<String, JsonNode>> fields = envelope.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (!"format".equals(field.getKey())) {
                writeField(xml, field.getKey(), field.getValue());
            }
        }
        xml.writeEndObject();
    }

    private static void writeField(ToXmlGenerator xml, String name, JsonNode value) throws IOException {
        xml.writeFieldName(name);
        writeValue(xml, name, value);
    }

    private static void writeValue(ToXmlGenerator xml, String name, JsonNode value) throws IOException {
        if (value.isObject()) {
            xml.writeStartObject();
            if ("properties".equals(name)) {
                if (!value.isEmpty()) {
                    xml.writeArrayFieldStart("property");
                    Iterator<Map.Entry<String, JsonNode>> props = value.fields();
                    while (props.hasNext()) {
                        Map.Entry<String, JsonNode> prop = props.next();
                        xml.writeStartObject();
                        writeField(xml, "name", NODES.textNode(prop.getKey()));
                        writeField(xml, "values", prop.getValue());
                        xml.writeEndObject();
                    }
                    xml.writeEndArray();
                }
            } else {
                Iterator<Map.Entry<String, JsonNode>> fields = value.fields();
                while (fields.hasNext()) {
                    Map.Entry<String, JsonNode> field = fields.next();
                    writeField(xml, field.getKey(), field.getValue());
                }
            }
            xml.writeEndObject();
        } else if (value.isArray()) {
            String itemName = VMFJournalXml.ARRAY_ENTRIES.get(name);
            if (itemName == null) {
                throw new IOException("Unsupported journal XML array field <" + name + ">");
            }
            xml.writeStartObject();
            if (!value.isEmpty()) {
                xml.writeArrayFieldStart(itemName);
                for (JsonNode item : value) {
                    writeValue(xml, itemName, item);
                }
                xml.writeEndArray();
            }
            xml.writeEndObject();
        } else if (value.isNull()) {
            xml.writeStartObject();
            xml.setNextIsAttribute(true);
            xml.writeStringField("null", "true");
            xml.setNextIsAttribute(false);
            xml.writeEndObject();
        } else {
            String text = value.asText();
            if (text.codePoints().allMatch(VMFJournalXml::preservesAsXmlText)) {
                xml.writeString(text);
            } else {
                xml.writeStartObject();
                xml.setNextIsAttribute(true);
                xml.writeStringField("encoding", "base64");
                xml.setNextIsAttribute(false);
                xml.setNextIsUnwrapped(true);
                xml.writeFieldName("");
                xml.writeString(Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)));
                xml.writeEndObject();
            }
        }
    }

    static ObjectNode read(JsonParser parser) throws IOException {
        if (parser.currentToken() == null) {
            parser.nextToken();
        }
        String rootName = ChangeJournal.FORMAT;
        if (parser instanceof FromXmlParser) {
            FromXmlParser xml = (FromXmlParser) parser;
            XMLStreamReader stax = xml.getStaxReader();
            JsonStreamContext parent = parser.getParsingContext() == null ? null : parser.getParsingContext().getParent();
            boolean atRoot = parent == null || parent.inRoot();
            if (atRoot && stax != null && stax.getEventType() == XMLStreamConstants.START_ELEMENT) {
                rootName = stax.getLocalName();
                if (!ChangeJournal.FORMAT.equals(rootName)) {
                    throw VMFJournalXml.invalid(rootName, "expected a <" + ChangeJournal.FORMAT + "> root");
                }
                if (stax.getAttributeCount() > 0) {
                    throw VMFJournalXml.invalid(rootName, "unexpected attributes");
                }
            }
        }
        ObjectNode envelope = readObject(parser, rootName);
        envelope.put("format", ChangeJournal.FORMAT);
        return envelope;
    }

    private static JsonNode readElement(JsonParser parser, String name) throws IOException {
        if (VMFJournalXml.OBJECTS.contains(name)) return readObject(parser, name);
        if (VMFJournalXml.TEXT.contains(name)) return readText(parser, name);
        if (VMFJournalXml.NUMBERS.contains(name)) return readNumber(parser, name);
        if ("properties".equals(name)) return readProperties(parser);
        String itemName = VMFJournalXml.ARRAY_ENTRIES.get(name);
        if (itemName == null) throw VMFJournalXml.invalid(name, "unknown element");
        return readArray(parser, name, itemName);
    }

    private static ObjectNode readObject(JsonParser parser, String elementName) throws IOException {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return NODES.objectNode();
        }
        if (token == JsonToken.VALUE_STRING) {
            if (parser.getText().trim().isEmpty()) {
                return NODES.objectNode();
            }
            throw VMFJournalXml.invalid(elementName, "expected only child elements");
        }
        if (token != JsonToken.START_OBJECT) {
            throw VMFJournalXml.invalid(elementName, "expected XML element object");
        }
        ObjectNode fields = NODES.objectNode();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            if (parser.currentToken() != JsonToken.FIELD_NAME) {
                throw VMFJournalXml.invalid(elementName, "expected child element name");
            }
            String childName = parser.currentName();
            if (childName == null || childName.isEmpty()) {
                JsonToken textToken = parser.nextToken();
                if (textToken == JsonToken.VALUE_STRING && parser.getText().trim().isEmpty()) {
                    continue;
                }
                throw VMFJournalXml.invalid(elementName, "expected only child elements");
            }
            if (fields.has(childName)) {
                throw VMFJournalXml.invalid(childName, "duplicate field");
            }
            parser.nextToken();
            fields.set(childName, readElement(parser, childName));
        }
        return fields;
    }

    private static ArrayNode readArray(JsonParser parser, String wrapperName, String itemName) throws IOException {
        JsonToken token = parser.currentToken();
        ArrayNode items = NODES.arrayNode();
        if (token == JsonToken.VALUE_NULL) {
            return items;
        }
        if (token == JsonToken.VALUE_STRING) {
            if (parser.getText().trim().isEmpty()) {
                return items;
            }
            throw VMFJournalXml.invalid(wrapperName, "expected only child elements");
        }
        if (token != JsonToken.START_OBJECT) {
            throw VMFJournalXml.invalid(wrapperName, "expected XML list wrapper");
        }
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            if (parser.currentToken() != JsonToken.FIELD_NAME) {
                throw VMFJournalXml.invalid(wrapperName, "expected <" + itemName + ">");
            }
            String childName = parser.currentName();
            if (childName == null || childName.isEmpty()) {
                JsonToken textToken = parser.nextToken();
                if (textToken == JsonToken.VALUE_STRING && parser.getText().trim().isEmpty()) {
                    continue;
                }
                throw VMFJournalXml.invalid(wrapperName, "expected only child elements");
            }
            if (!itemName.equals(childName)) {
                throw VMFJournalXml.invalid(childName, "expected <" + itemName + ">");
            }
            parser.nextToken();
            items.add(readElement(parser, itemName));
        }
        return items;
    }

    private static ObjectNode readProperties(JsonParser parser) throws IOException {
        JsonToken token = parser.currentToken();
        ObjectNode properties = NODES.objectNode();
        if (token == JsonToken.VALUE_NULL) {
            return properties;
        }
        if (token == JsonToken.VALUE_STRING) {
            if (parser.getText().trim().isEmpty()) {
                return properties;
            }
            throw VMFJournalXml.invalid("properties", "expected only child elements");
        }
        if (token != JsonToken.START_OBJECT) {
            throw VMFJournalXml.invalid("properties", "expected XML properties element");
        }
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            if (parser.currentToken() != JsonToken.FIELD_NAME) {
                throw VMFJournalXml.invalid("properties", "expected <property>");
            }
            String childName = parser.currentName();
            if (childName == null || childName.isEmpty()) {
                JsonToken textToken = parser.nextToken();
                if (textToken == JsonToken.VALUE_STRING && parser.getText().trim().isEmpty()) {
                    continue;
                }
                throw VMFJournalXml.invalid("properties", "expected only child elements");
            }
            if (!"property".equals(childName)) {
                throw VMFJournalXml.invalid(childName, "expected <property>");
            }
            parser.nextToken();
            ObjectNode property = readObject(parser, "property");
            if (property.size() != 2 || !property.has("name") || !property.has("values")) {
                throw VMFJournalXml.invalid("property", "expected a <name> and <values>");
            }
            String name = property.get("name").textValue();
            if (properties.has(name)) {
                throw VMFJournalXml.invalid("property", "duplicate property name");
            }
            properties.set(name, property.get("values"));
        }
        return properties;
    }

    private static JsonNode readNumber(JsonParser parser, String elementName) throws IOException {
        JsonToken token = parser.currentToken();
        if (token != JsonToken.VALUE_STRING && token != JsonToken.VALUE_NUMBER_INT) {
            throw VMFJournalXml.invalid(elementName, "expected a decimal integer");
        }
        return VMFJournalXml.parseInteger(parser.getText(), elementName);
    }

    private static JsonNode readText(JsonParser parser, String elementName) throws IOException {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return NODES.textNode("");
        }
        if (token == JsonToken.VALUE_STRING) {
            return NODES.textNode(parser.getText());
        }
        if (token != JsonToken.START_OBJECT) {
            throw VMFJournalXml.invalid(elementName, "expected XML text element");
        }
        String nullAttr = null;
        String encodingAttr = null;
        String textBody = null;
        int fieldCount = 0;
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            if (parser.currentToken() != JsonToken.FIELD_NAME) {
                throw VMFJournalXml.invalid(elementName, "unexpected XML structure");
            }
            String field = parser.currentName();
            JsonToken valueToken = parser.nextToken();
            if (valueToken != JsonToken.VALUE_STRING && valueToken != JsonToken.VALUE_NULL) {
                throw VMFJournalXml.invalid(elementName, "expected only text");
            }
            String value = valueToken == JsonToken.VALUE_NULL ? "" : parser.getText();
            if ("".equals(field)) {
                if (textBody != null) {
                    throw VMFJournalXml.invalid(elementName, "expected only text");
                }
                textBody = value;
            } else if ("null".equals(field)) {
                if (nullAttr != null) {
                    throw VMFJournalXml.invalid(elementName, "unexpected attributes or null text");
                }
                nullAttr = value;
                fieldCount++;
            } else if ("encoding".equals(field)) {
                if (encodingAttr != null) {
                    throw VMFJournalXml.invalid(elementName, "unexpected attributes or null text");
                }
                encodingAttr = value;
                fieldCount++;
            } else {
                throw VMFJournalXml.invalid(elementName, "unexpected attributes or null text");
            }
        }
        if (fieldCount == 0) {
            return NODES.textNode(textBody == null ? "" : textBody);
        }
        if (fieldCount == 1 && "text".equals(elementName) && "true".equals(nullAttr)
                && (textBody == null || textBody.isBlank())) {
            return NODES.nullNode();
        }
        if (fieldCount == 1 && "base64".equals(encodingAttr)) {
            return VMFJournalXml.decodeBase64(textBody == null ? "" : textBody, elementName);
        }
        throw VMFJournalXml.invalid(elementName, "unexpected attributes or null text");
    }
}
