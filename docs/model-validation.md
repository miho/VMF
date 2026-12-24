# Model validation

Declare property constraints on getters in the VMF model interface. Multiplicity counts values or relationship targets. The other constraints check a present scalar value. The generator rejects malformed declarations and carries constraints from inherited getters into the generated reflection metadata. Constraints from multiple declarations are cumulative.

```java
interface RunWindow {
    @Multiplicity(lower = 1)
    @Length(min = 1, max = 24)
    @Pattern("^[A-Z][A-Z0-9_-]*$")
    String getLabel();

    @Range(min = "0")
    double getStart();

    @Range(min = "0", max = "24", maxInclusive = false)
    double getEnd();

    boolean isScheduled();
    String getSchedule();
}
```

| Constraint | VMF semantics | Draft-07 projection |
| --- | --- | --- |
| `@Multiplicity` | Counts a present scalar, collection members, or map entries. Null slots in legacy model lists count as zero targets. | `required` when a represented property must be supplied, `minItems` and `maxItems` for arrays, `minProperties` and `maxProperties` for string-keyed maps. A scalar with upper bound zero can be omitted or null. |
| `@Range` | Inclusive or exclusive decimal bounds on byte, short, int, long, float, and double, including their boxed types. Use a decimal string for each specified bound to preserve precision. A range rejects non-finite numbers. | `minimum`, `maximum`, `exclusiveMinimum`, and `exclusiveMaximum` as JSON numbers. |
| `@Length` | Inclusive Unicode code-point count for strings. The default maximum is unbounded. | `minLength`, `maxLength` |
| `@Pattern` | Searches for a matching substring. Use anchors to require a whole-string match. Portable patterns support ASCII literals, positive character classes, grouping, alternation, quantifiers, and anchors. Use `portable = false` for Java expressions outside that subset. | `pattern` for portable expressions, including a strict end anchor. Java-only expressions run on the model. |

For a nullable property, range, length, and pattern are evaluated only when it has a value. An empty string counts as a value. Require a nonempty string with multiplicity and length together.

## Validate a model

Call `window.vmf().content().validate()` after building the model or completing a group of edits. The returned `ValidationReport` includes all declared constraints on the window and its contained objects. Its immutable `getIssues()` list contains each issue's code, severity, object, and path. Use `getMultiplicityViolations()` for typed bounds diagnostics.

```java
var report = window.vmf().content().validate();
if (!report.isValid()) {
    report.getIssues().forEach(System.out::println);
}
```

Use a configured `ModelValidator` to add application rules or follow non-containment references. It runs the same declared checks as `content().validate()`.

```java
var validator = ModelValidator.builder()
        .withRule(RunWindow.class, (window, context) -> {
            if (window.getEnd() < window.getStart()) {
                context.report(ValidationIssue.Severity.ERROR, "window.order", "end",
                        "End must be at or after start");
            }
            if (window.isScheduled() && window.getSchedule() == null) {
                context.report(ValidationIssue.Severity.ERROR, "window.schedule.required", "schedule",
                        "A scheduled window needs a schedule");
            }
        })
        .build();

var configuredReport = validator.validate(window);
```

The default scope is the containment tree. Use `withFollowReferences(true)` to include non-containment targets, including inline immutable reference values. A referenced target is visited once by identity. Use `withGraphRule` to run a rule once for the root after the object rules. Only errors make the report invalid. Paths use JSON Pointer syntax with VMF property names and collection indices.

If you used the earlier snapshot API that returned a list, recompile the caller and use `report.getMultiplicityViolations()` to recover those diagnostics. The model generator and runtime must have matching versions to pick up new declarations.

For live feedback while editing a single property, see [incremental queries and validation](incremental-queries.md).
Optional libraries on all four targets keep one warning per affected object and refresh its path
when the object moves. Continue to run full validation for document constraints and rules
with dependencies across properties or objects.

## Check an edit

In 0.7.0-SNAPSHOT, drafts can stay incomplete. Use `validate` to display
diagnostics. Call `requireValid` at the point where errors should stop an
action. Both inspect the current object and its containment tree. Warnings
alone pass. Catch the exception **outside** the atomic body to allow rollback.

An ordinary list with `@Multiplicity(lower = 1)` can be cleared and refilled in
one atomic edit. Checking while it is empty rejects the intermediate state.
Check after refilling it instead. A declared minimum alone does not force
validation at commit. A unique key or an enforced upper bound is a separate
constraint. See the [supported edit shapes](observing-models.md#edit-and-rollback).

| Target | Check before returning | Read diagnostics after rejection |
|---|---|---|
| Java | `root.vmf().content().requireValid()` | `ModelValidationException.getReport().getIssues()` |
| C# | `root.RequireValid()` | `ModelValidationException.Report.Issues` |
| TypeScript | `root.requireValid()` | `ModelValidationError.issues` |
| Python | `root.require_valid()` | `ModelValidationError.issues` |

```java
try {
    window.vmf().atomicEdit(() -> {
        window.setEnd(proposedEnd);
        validator.requireValid(window);
    });
} catch (ModelValidationException ex) {
    ex.getReport().getIssues().forEach(System.out::println);
}
```

The configured Java validator above includes the application rule. C# has
`validator.RequireValid(root)`. In TypeScript and Python you can pass the
combined issue list or tuple to the runtime's `requireValid(issues)` or
`require_valid(issues)`. Validation runs when called. A later write can
invalidate the model again. An ordinary `edit` keeps successful writes when
this check throws. See [edit and rollback](observing-models.md#edit-and-rollback).

## Validate on import and export a schema

The standard Jackson read path keeps its existing behavior. For a validated import, configure the same validator you use for application validation.

```java
var mode = VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL;
var mapper = new ObjectMapper().registerModule(VMFJacksonModule.newInstance(mode)
        .withReferences(true)
        .withModelValidator(validator));
var schema = VMFJsonSchemaGenerator.newInstance(mode)
        .withReferences(true)
        .withTypeConstraint(RunWindow.class, Map.of(
                "if", Map.of(
                        "required", List.of("scheduled"),
                        "properties", Map.of("scheduled", Map.of("const", true))),
                "then", Map.of("required", List.of("schedule"))))
        .generateSchemaAsString(RunWindow.class);
```

The hook runs once on the outermost VMF model after builder defaults, containment, and reference resolution. If the report has errors, the read throws `VMFValidationException` with the report. Wire-level parsing and reference checks can fail earlier.

The generated schema describes the document fields. It uses Jackson names for required fields and accounts for values that the reader can supply by default or reconstruct from relationships. A serialized legacy model list may contain null slots. Its Draft-07 schema can check whether at least one target is present, while the model validator checks the exact bounds on actual targets. Identity, resolved reference types, and key uniqueness are checked by the model or codec. Java-only regexes and arbitrary application rules execute in the model validator. The `withTypeConstraint` call above expresses the schedule rule for the exact type in its wire schema, using serialized field names. The comparison between `start` and `end` runs in the model validator.

## Share a model schema with editors

Generate a Draft-07 file on the build JVM from the compiled Java root type.
Ship that file alongside the generated C#, TypeScript or Python models. A JSON
editor or validator can load it without running Java or installing VMF.
For a reference-aware model with the declared wire type aliases, use

```java
var schema = VMFJsonSchemaGenerator.newInstance()
        .withModelWireTypeAliases(Panel.class)
        .withReferences(true)
        .generateSchemaAsString(Panel.class);
Files.writeString(Path.of("Panel.schema.json"), schema);
```

Match the writer's reference mode, type names and custom wire constraints.
Regenerate the file when the model or profile changes. Associate the schema
with the document in the editor configuration so that the model acquires
no extra field. The [four-target test](../conformance/protobuf/evolution/SchemaCheck.java)
validates actual output from two revisions against their Java-generated schemas.
Run `:vmf:verifyProtobufEvolution` and inspect
`core/build/protobuf/evolution/schemas/{v1,v2}/Panel.schema.json`.

A [portable journal](change-journal.md#portable-journal-formats) has a separate
schema. A snapshot describes the model at one position. A journal describes
operations relative to that position.

## Design references

- EMF's base validator checks feature multiplicity and datatype conformance and can dispatch further invariants to a validation delegate. Eclipse OCL and Epsilon plug into that mechanism. [EMF validator](https://github.com/eclipse-emf/org.eclipse.emf/blob/b940729ba08b2499b08ff505d9f038e2e33cdc73/plugins/org.eclipse.emf.ecore/src/org/eclipse/emf/ecore/util/EObjectValidator.java) · [Eclipse OCL delegates](https://help.eclipse.org/latest/topic/org.eclipse.ocl.doc/help/Delegates.html) · [Epsilon EMF integration](https://eclipse.dev/epsilon/doc/articles/evl-emf-integration/)
- SHACL distinguishes cardinality, value range, and string constraints. Jakarta Validation likewise separates presence from checks such as size and pattern, and offers programmatic validators. [SHACL Core](https://www.w3.org/TR/shacl/#core-components) · [Jakarta Validation](https://jakarta.ee/specifications/bean-validation/3.1/jakarta-validation-spec-3.1)
- Pydantic separates field constraints and programmatic validation hooks and documents regex engine differences. VMF makes the portable regex subset explicit for Draft-07 projection. [Pydantic fields](https://docs.pydantic.dev/latest/concepts/fields/#field-constraints) · [Pydantic regex engine](https://docs.pydantic.dev/latest/api/config/#pydantic.config.ConfigDict.regex_engine) · [Draft-07 validation](https://json-schema.org/draft-07/json-schema-validation)
