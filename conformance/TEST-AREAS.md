# Areas of the C# conformance tests

The original classification below covered 1,002 test cases in 206 classes. They were written while
comparing the C# target with Java feature by feature, so they test C#'s implementation, not a contract.
For current target claims, see the [module table](portable/CONTRACT.md#modules).
All four targets now share the [portable journal profile](portable/CONTRACT.md#portable-journal-profile)
(JP1–JP6) in JSON and typed Protobuf. The D rules in the historical counts below
describe the extended Java and C# profile.

This list assigns every class to one area, says whether the [portable contract](portable/CONTRACT.md)
covers the area, and records the architectural decision for every area:

- **Contract module.** The behavior is specified by rules and scenarios of the portable contract. Every target
  (Java, C#, TypeScript, Python, and any later one) implements it and passes the shared scenarios. The C# tests of
  the area remain C# regression tests where they cover C#-specific details beyond the contract.
- **Extended contract module.** The behavior is specified by rules of an extended module of the contract: a module
  beyond the minimum that a target may claim. Java and C# claim it, TypeScript and Python do not have to. Until the
  module has shared scenarios, the paired Java and C# tests of the area are its check, and the contract names them
  rule by rule. A preview module can still change.
- **C#-only.** The feature stays in the C# runtime, which matches Java there, and its C# tests remain its only
  check. Other targets do not have to offer it. Nothing changes in the code: the decision records that the
  feature is outside the contract. Java has these features too (except C# platform integration such as
  `INotifyPropertyChanged`); "C#-only" means that of the non-Java targets, only C# is required to offer them.
- **Dropped.** The feature is removed from the C# runtime together with its tests. Java keeps it.

The original classification identified cross-language rules for 19 of the 24 areas. For 17 it does so through its portable modules (87
rules across 13 modules, with at least two independent scenarios per rule — 261 scenarios in total, running on Java,
C#, TypeScript, and Python). For 2 it does so through extended modules (`xml`, `yaml` and the preview `journal`: 28
rules, checked by paired Java and C# tests). The column "Contract" names the rules and says where they cover an area
only in part. Core modeling features are separated from serialization: JSON is the universal interchange format
(`json` module), while XML, YAML and change journals are extended modules that Java and C# claim.

Counts below refer to that classification, including each case of a theory.

## Additional 0.5.1 snapshot coverage

| Test class | Scope |
|---|---|
| [ModelTypeCatalogTests](csharp/ModelTypeCatalogTests.cs) and [ReflectionConformance](java/ReflectionConformance.java) | [Portable reflection](portable/scenarios/reflection.json) (F4–F5) covers fresh instances and named builder inputs. The paired tests also check native builder types, ownership, maps and invalid arguments. |
| [BehaviorTests](behavior-csharp/BehaviorTests.cs) and [BehaviorConformance](behavior-java/BehaviorConformance.java) | [Portable reflection](portable/scenarios/reflection.json) (F6–F7) covers delegated operations, overloads, inheritance, replacements and read-only views. The [Java](applied-call-java/AppliedCallsConformance.java) and [C#](applied-call-csharp/AppliedCallsTests.cs) tests exercise generic signatures and jagged arrays. |
| [EditTests](csharp/EditTests.cs) | Extended preview `edits` (U1–U5), paired with [EditConformance](java/EditConformance.java) |
| [ReferenceUsageTests](csharp/ReferenceUsageTests.cs) | Extended preview `reference-usages` (I1–I3), paired with [ReferenceUsageConformance](java/ReferenceUsageConformance.java) |
| [SyncScenarios.cs](sync/SyncScenarios.cs) and [SyncCost.cs](sync/SyncCost.cs) | Extended preview `sync` (S1–S6), paired with [SyncScenarios.java](sync/SyncScenarios.java) and [SyncCost.java](sync/SyncCost.java) using the [same edits](sync/scenarios.json) |
| [PanelQuery.cs](query/PanelQuery.cs) and [QueryCost.cs](query/QueryCost.cs) | Extended preview `incremental-queries` (W1–W4), paired with [PanelQuery.java](query/PanelQuery.java) and [QueryCost.java](query/QueryCost.java) |
| [PropertyDescriptorTests](csharp/PropertyDescriptorTests.cs) | Extended preview `typed-properties` (A1–A4), paired with [PropertyDescriptorConformance](java/PropertyDescriptorConformance.java) and the [compiler checks](descriptors) |
| [NativeListBindingTests](csharp/NativeListBindingTests.cs) | .NET collection and property notifications over VMF ordered collections |
| [StableIdAndAutoJournalBindingTests](csharp/StableIdAndAutoJournalBindingTests.cs) | D11 diagnostics for individual replay header mismatches |


## How the suite was trimmed

The suite had 1280 cases in 866 test methods. In November 2026, 239 methods (283 cases) were removed: those that
detected nothing which the remaining tests and the portable scenarios do not detect as well. A test stayed if

- it exchanges documents with the Java programs or reads one of the shared expectations in `fixtures/` (268
  methods), so the gate still checks every such file in both languages; or
- it was written together with a change of the runtime, to pin that change (14 methods); or
- it guards against something a seeded fault cannot show: recursion that is as deep as a limit allows, the
  largest sequence numbers, concurrent use (6 methods); or
- the remaining tests, together with the portable scenarios, needed it (339 methods) to still
  - notice every fault that the full suite noticed. Mutation testing (Stryker.NET 5.1) changed the runtime in
    9,521 places, one at a time. The full suite and the scenarios noticed 6,799 of the changes, the scenarios
    by themselves 1,717. About 2,160 further changes could not be tried, because the changed code does not
    compile;
  - reach every place of the runtime that the full suite reached: every line, and every expression or
    statement that mutation testing changed, also where no test noticed the change;
  - run every shape of generated model code that the full suite ran: a line of generated code with the names
    of the model replaced by placeholders. The full suite ran 2,304 shapes, and each is one variant of what the
    generator writes.

Afterwards the mutation run was repeated with the remaining tests: they noticed 6,793 of the 6,799 changes again.
None of the six others went with a removed test. The tests that had noticed five of them are still there, and
they notice these changes only in some runs of the instrumented runtime, not when the change is made by hand;
the sixth was a timeout of the first run. Suite and scenarios together still cover the same runtime lines.

What this does not show: a removed test may have checked something that no seeded fault resembles and that no
line or shape tells apart. Tests that pin behavior the contract leaves open, such as the listener order beyond
E7 to E9, were measured like all others. The removed tests are in the history of this folder.

To repeat the mutation run, give the test hosts a larger stack (`DOTNET_DefaultStackSize=1000000`): the
instrumented runtime has larger stack frames, and the YAML depth test otherwise overflows the stack, which ends
every run early and makes its results useless.

## What the suite covers

Measured on 2026-11-28 with `dotnet-coverage` (line coverage of `Mihosoft.Vmf.Runtime`; each test method was also run
alone), Stryker.NET (see above) and JaCoCo (generator lines reached while generating each model set):

- **Runtime lines.** The suite covers 95.0% of the runtime's 9,415 coverable lines, the portable scenarios
  35.1%. All but 13 of the lines the scenarios cover are also covered by the suite. The 60% that only the suite
  covers are the features that had no scenarios then: journals, patches, diff and merge, JSON schema, XML and YAML,
  cursors, feature bundles, builders, summaries.
- **Seeded faults.** The suite and the scenarios notice 71% of the 9,521 seeded faults. 794 are in code that no
  test runs, and 1,928 change nothing that a test checks. Line coverage is the weaker measure: a test can run a
  line without checking what it does.
- **Generator.** The portable, stock (every test-suite and vmf-jackson model) and workshop models reach 5,703
  generator lines for C#. The 36 conformance model sets add 606 lines (9.6%). A single set reaches 348 of them,
  and 308 of those belong to the sets of the behavior, hierarchy, default and applied-call areas; 19 sets reach
  no line of their own. The trim removed no model set: each still has tests.
- **Time.** The 997 cases run in 1 to 3 seconds. The gate takes about 7 minutes; that is code generation and
  compilation of the 36 model sets in two languages, not test execution, so the trim did not shorten it.

The column "Own lines" is the number of runtime lines that only the tests of that area cover. The recommendations
are from before the trim: where one says to trim or to drop tests, the trim has removed what it could show to be
superfluous, and what remains open is the decision about the area.

| Area | Cases | Own lines | Contract | What the tests check | Recommendation | Decision |
|---|---:|---:|---|---|---|---|
| Containment, opposites, references | 147 | 142 | core C, R | moves, ownership, cycles, opposite updates, equal-but-distinct objects, aliasing in bulk edits | Keep as C# regression tests; the contract states the cross-language rules. Review the tests that pin internal details (sparse slots, alias resolvers, held views). | Contract module (`core`: C, R); C# tests kept as C# regression suite (2026-11-29). |
| Scalars and scalar lists | 22 | 11 | core T | defaults, extreme values, constraints, capacity checks, set membership | Keep as C# regression tests. | Contract module (`core`: T); C# tests kept as C# regression suite (2026-11-29). |
| Events | 70 | 22 | E | property, list, set and reference-list events, local and recursive listeners | Keep as C# regression tests. | Contract module (`events`: E); raw/direct property & collection listeners stay C#-only (2026-11-29). |
| Listener order and reentrancy | 43 | 8 | E7, E8, E9, H4; the rest deliberately unspecified | the order in which listeners of several objects and scopes are called, edits made inside listeners, subscriptions changed during delivery | The tests follow E7 to E9 and H4; traces that mix model, view and raw listeners are compared per kind. The cases about subscriptions changed during delivery, exceptions and recordings started inside listeners pin behavior the contract leaves open: keep them only as long as C# promises that behavior. | Rules E7 to E9 and H4 decided (2026-11-27); Java and C# changed to them. Unspecified cases stay C#-only (2026-11-29). |
| History | 4 | 0 | H | undo and redo of opposite updates | Keep as C# regression tests. | Contract module (`history`: H); C# tests kept as C# regression suite (2026-11-29). |
| Views and immutables | 30 | 45 | V | read-only projections, live read-only lists, immutable values and their bases, getter-only traits | Keep as C# regression tests. | Contract module (`views`: V); C# tests kept as C# regression suite (2026-11-29). |
| Equality and copies | 13 | 27 | Q, N | content equality, equality modes, deep copies; shallow copies (not in the contract) | Keep. Shallow copy: C#-only, or a contract rule if every target should offer it. | Contract modules (`core`: Q; `equality-modes`/`identity-equality`: N). Shallow copy: C#-only for now (candidate for future contract extension) (2026-11-29). |
| Reflection | 8 | 20 | F | property order and annotations; type catalog and default metadata (not in the contract) | Keep. | Contract module (`reflection`: F1–F3, including unified reserved `vmf:*` metadata); type catalog, reflection writes and default metadata stay C#-only (2026-11-29). |
| JSON documents | 35 | 14 | J | reference-aware and plain documents, stable `@Id` references (`J7`), references by value, real-model round trips | Keep. | Contract module (`json`: J1–J7); JSON is the universal cross-language serialization format (2026-11-29). |
| XML and YAML | 66 | 32 | M, Y (extended modules) | XML and YAML snapshots, nil collections, XML attributes | C#-only, unless XML or YAML documents must pass between languages (then a module, and TypeScript needs it too). JSON is the exchange format today. | Extended contract modules `xml` (M1–M10) and `yaml` (Y1–Y6), claimed by Java and C# (2026-12-02); the paired tests of this area check them until they have scenarios. Reader strictness beyond the rules (depth limits, rejected XML and YAML constructs) stays C#-only. Before: C#-only (2026-11-29). |
| Journals, patches, diff, merge, versions | 117 | 239 | D (extended module, preview) for journals; patches, diff, merge and versions none | the V1 change journal and its file format, positional and creation journals, checkpoints, model patches, merges, shared diffs, model versions | Largest area. If change journals are meant to pass between languages, make them a module with a format specification and a few dozen scenarios once the journal design is final (it is a preview); otherwise C#-only. | Extended contract module `journal` (D1–D12) as a preview, claimed by Java and C# (2026-12-02): recording, documents and replay; the paired tests of this area check it until it has scenarios. Model patches, diff, merge, versions and history seek stay C#-only for now. Before: defer until V1 leaves preview (2026-11-29). |
| Validation and schema | 47 | 192 | L for the declared constraints; JSON schema none | configured validation, constraints, multiplicities, JSON schema generation | The declared constraints are contract module L: keep a few C# cases for the C# API. Application rules and JSON schema generation stay C#-only (most of the own lines are schema generation). | Contract module (`validation`: L) for declared constraints; custom `ModelValidator` rules and Draft-07 JSON Schema generation stay C#-only (2026-11-29). |
| Keyed containment, maps, sets | 50 | 12 | K | keyed collections, maps, identity keys, sets of scalars and their events | Contract module K (29 scenarios on all three targets). Trim to the cases that test the C# collection classes beyond the rules. | Contract module (`collections`: K); C# tests kept as C# regression suite (2026-11-29). |
| Behavior delegation and roles | 27 | 0 | B | @DelegateTo bindings, behavior hierarchies, role variants, applied calls | Contract module B. The tests add no runtime line; their models add generator lines (role resolution). Keep the models in a generate-and-compile check and one test per kind of binding; drop the 13 one-test role variants. | Contract module (`behavior`: B); C# tests kept as C# regression suite (2026-11-29). |
| Defaults beyond literals | 79 | 81 | K12 (collection defaults), X2 (enum defaults); the rest none | executable, dynamic, managed, hooked and reference defaults and their precedence | Collection and enum defaults are in the contract. Executable and hooked defaults run host code: C#-only. Trim the variants. | Contract rules (`K12`, `X2`) for literal collection & enum defaults; host-code/executable/hooked defaults stay target-specific (2026-11-29). |
| Builders and apply | 32 | 33 | none (API shape is unspecified) | builders, applyFrom/applyTo, appended collections | C#-only. | C#-only (creation API shape is language-idiomatic per T3) (2026-11-29). |
| Cursors and traversal | 21 | 213 | G (traversal module) | containment and reference cursors, traversal | C#-only, or drop the feature if no C# user needs it: these tests are the only cover of 213 runtime lines. | Contract module (`traversal`: G1–G6); Java (`VIterator`), C# (`ModelGraphCursor`), and TypeScript (`ModelGraphCursor`) all pass the shared scenarios (2026-11-29). |
| External types, enums, codecs | 48 | 48 | X | bindings of custom Java value types, enums, snapshot codecs, untyped objects | Contract module X. Keep the cases about C# codecs and bindings. | Contract module (`externals`: X); C# codec/binding tests kept as C# regression suite (2026-11-29). |
| Generics, redeclaration, covariance | 79 | 68 | T7, T8 for redeclared properties and scalar type parameters; the rest none | generic model types and bounds, redeclared and covariant properties, untyped lists, concrete bases | The contract covers what all targets generate. The other cases test the C# generator: keep one per generated shape. | Contract rules (`T7`, `T8`) for portable generics/redeclaration; C#-specific generator shapes kept as C# regression suite (2026-11-29). |
| Real-model ports | 34 | 30 | partly | models from existing VMF users (DevCom, MiniClang, VFlow, ...) end to end | Keep as acceptance tests. | Keep as acceptance tests (TypeScript also compiles the 73 stock models via `:vmf:verifyTypeScriptStockModels`) (2026-11-29). |
| Feature bundles | 12 | 246 | none | plugin composition and feature persistence | C#-only. | C#-only (optional plugin serialization feature) (2026-11-29). |
| List operations beyond the contract | 10 | 46 | none | sorting and predicate removal on lists, their undo | C#-only, or contract rules if every target should offer sort and removeIf. | C#-only for now (`sort` and `removeIf`/`RemoveWhere` are candidates for future contract extension) (2026-11-29). |
| Summaries and toString | 4 | 47 | deliberately unspecified | Java-compatible summary and toString formats | Drop, or keep a minimal smoke test: formats are not part of any contract. | C#-only (diagnostic `ToString`/`FormatSummary`; exact format remains unspecified by contract) (2026-11-29). |
| C# platform integration | 4 | 26 | none | INotifyPropertyChanged | C#-only. | C#-only (idiomatic .NET platform notifier; verified across scalars, containment, opposites, and read-only views) (2026-11-29). |

## Classes per area

**Containment, opposites, references** (147): OrdinaryContainmentTests (34), BulkListAliasTests (14), UnorderedContainmentTests (7), NamedRoleContainmentTests (6), OwningReplacementTests (2), ListReplacementTests (2), HierarchyTests (4), ArchiveTests (8), ReciprocalTests (17), SequenceRoleReciprocalTests (12), InheritedOppositeTests (5), SharedInverseTests (4), NamedInverseTests (2), GetterRoleOwnershipTests (4), GetterRoleReciprocalTests (4), GetterRoleSetOwnershipTests (3), StockReferenceIdentityTests (4), StockCollectionContractTests (2), ShipmentTests (3), ValueMatchingAliasTests (3), ContainmentMoveTests (7)

**Scalars and scalar lists** (22): ScalarTests (13), CollectionTests (9)

**Events** (70): ObservationTests (15), ContainmentObservationTests (6), CollectionObservationTests (3), DirectPropertyObservationTests (5), MixedListObservationTests (8), ReferenceListObservationTests (1), ModelIdentitySetObserverTests (12), ModeledRelationshipSetObserverTests (14), HandWrittenModelObservationTests (6)

**Listener order and reentrancy** (43): ObserverOrderTests (13), ScalarMembershipObserverRouteTests (30)

**History** (4): ReciprocalPropertyHistoryTests (4)

**Views and immutables** (30): ProjectedRelationshipTests (1), OpaquePropertyProjectionTests (2), ProjectedListLifetimeTests (1), ImmutableValueTests (2), ImmutableCollectionTests (6), ImmutableDataBasesTests (3), ImmutableAncestryTests (2), ImmutableSecondaryTests (2), ImmutableParentOrderTests (1), ImmutableCovariantTests (1), ImmutablePortSettingsTests (3), GetterOnlyTraitTests (6)

**Equality and copies** (13): ContentEqualityTests (4), MutableEqualityTests (1), InheritedEqualityTests (1), ImmutableEqualityTests (1), ShallowCopyTests (6)

**Reflection** (8): ReflectionTests (4), ReflectionAnnotationTests (1), StockPropertyOrderTests (1), ModelTypeCatalogTests (1), ReflectionBindingTests (1)

**JSON documents** (35): TypedValueReferencesTests (9), WorkshopGraphTests (15), StockJsonTests (3), StockCollectionPersistenceTests (4), StableIdAndAutoJournalBindingTests (4)

**XML and YAML** (66): XmlSnapshotTests (27), YamlTests (18), DeepXmlSnapshotTests (4), DeepYamlSnapshotTests (4), XmlNilCollectionsTests (10), ExternalXmlAttributeTests (3)

**Journals, patches, diff, merge, versions** (117): JournalTests (17), CreationJournalTests (18), JournalHistoryTests (9), PositionalJournalTests (7), CreationCollectionJournalTests (5), MembershipJournalTests (5), ExternalValueJournalTests (7), JournalPreviewVersionTests (6), JournalRegistryCompositionTests (3), JournalBindingTests (3), JournalCheckpointFactoryTests (1), JournalNativeCheckpointFactoryTests (2), KeyedUnorderedJournalTests (2), NamedRoleJournalTests (1), SecondaryReciprocalJournalTests (3), ModelPatchTests (14), ModelPatchUndoIdentityTests (1), StockModelMergeTests (2), StockModelSharedDiffTests (6), ModelVersionTests (4), ReadOnlyReplayCompatibilityTests (1)

**Validation and schema** (47): ConfiguredValidationTests (10), SnapshotSchemaTests (29), StockValidationSchemaTests (7), OwningValidationTests (1)

**Keyed containment, maps, sets** (50): KeyedTests (20), KeyedUnorderedOwnershipTests (8), KeyedGetterRoleOwnershipTests (3), KeyedOwningPredicateTests (2), KeyedBuilderCallbackTests (1), KeyedRedeclarationTests (1), GenericKeyedTests (2), GenericKeyTests (3), GenericIdentityKeyTests (3), StockPlainMapTests (5), ScalarMapObservationTests (2)

**Behavior delegation and roles** (27): BehaviorTests (1), BehaviorHierarchyTests (1), CombinedBehaviorTests (1), AbstractRoleBehaviorTests (1), CovariantRoleTests (1), DeepRoleTests (1), LocalBindingTests (1), NestedRoleTests (1), PrimarySpineTests (1), QualifiedBindingTests (1), RepeatedRoleTests (1), RoleContestTests (1), SecondaryBehaviorTests (1), SharedRoleTests (1), SiblingRoleTests (1), TrioRoleTests (1), ImmutableBehaviorTests (3), AppliedCallsTests (4), AbstractArgumentsTests (3), StockDelegationTests (1)

**Defaults beyond literals** (79): ExecutableDefaultTests (5), ImmutableExecutableDefaultTests (2), DynamicDefaultsTests (5), InheritedManagedDefaultsTests (13), HookedManagedDefaultsTests (6), HookReferenceDefaultsTests (2), InheritedMixedDefaultsTests (1), InheritedReferenceDefaultsTests (1), MixedDefaultTests (2), DefaultTests (1), DefaultPrecedenceTests (2), CollectionDefaultTests (7), StockCollectionDefaultTests (1), ReferenceDefaultTests (4), StockReferenceDefaultTests (3), ProjectedDefaultsTests (1), TraitProviderDefaultsTests (2), ScalarHookTests (7), ConstantExpressionTests (3), ReflectionDefaultTests (3), SnapshotCollectionBehaviorTests (8)

**Builders and apply** (32): ArchiveBuilderTests (2), OrdinaryOwningBuilderTests (4), OrderedReferenceBuilderTests (3), StockReferenceBuilderTests (6), StockReciprocalListBuilderTests (2), StockManagedBuilderTests (3), StockOwnershipBuilderTests (3), StockScalarGetterBuilderTests (1), StockSharedParentBuilderTests (3), StockSingularOwningBuilderTests (1), StockAbstractCustomerBuilderTests (2), ScalarCollectionApplyTests (2)

**Cursors and traversal** (21): ContainmentCursorTests (7), ReferenceCursorTests (6), RetainedContainmentCursorTests (2), UnorderedCursorTests (3), StockCursorInsertTests (1), StockTraversalTests (2)

**External types, enums, codecs** (48): GeneratedExternalBindingTests (8), StockExternalBindingTests (4), StockRawExternalTypesTests (6), EnumBindingTests (4), GenericEnumBindingTests (5), ExternalSnapshotCodecTests (13), OpenScalarChannelTests (4), LegacyObjectTests (4)

**Generics, redeclaration, covariance** (79): GenericBoundTests (5), NominalBoundTests (6), GenericValueTests (4), GenericScalarTests (2), NumericGenericTests (2), GenericRoleMetadataTests (2), RedeclarationTests (2), CollectionRedeclarationTests (12), ExactRedeclarationsTests (4), UntypedListTests (10), ValueChoiceTests (4), CovarianceTests (4), ArrayDeclarationTests (4), DelegatedListsTests (3), ConcreteBasesTests (9), StockPropertyInheritanceTests (1), SecondaryScalarTests (4), MixedManifestTests (1)

**Real-model ports** (34): StockDevComTests (8), StockMiniClangTests (3), StockVFlowTests (3), StockNamedHostTests (5), StockUnparserMarkerTests (1), StockModelRegistryTests (2), StockCodeEntityTests (1), StockApplicationAliasTests (7), WarehousePromotionTests (4)

**Feature bundles** (12): FeatureBundleTests (12)

**List operations beyond the contract** (10): ListPredicateTests (2), OwningPredicateTests (1), ScalarListSortTests (4), StockOwningSortTests (3)

**Summaries and toString** (4): ModelSummaryTests (3), MutableToStringTests (1)

**C# platform integration** (4): NativePropertyChangedTests (4)
