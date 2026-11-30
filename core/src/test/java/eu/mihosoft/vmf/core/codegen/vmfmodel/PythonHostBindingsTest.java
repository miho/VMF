package eu.mihosoft.vmf.core.codegen.vmfmodel;

import eu.mihosoft.vmf.GenerationTarget;
import eu.mihosoft.vmf.VMF;
import eu.mihosoft.vcollections.VMap;
import eu.mihosoft.vmf.core.Annotation;
import eu.mihosoft.vmf.core.DefaultValue;
import eu.mihosoft.vmf.core.DelegateTo;
import eu.mihosoft.vmf.core.ExternalType;
import eu.mihosoft.vmf.core.Immutable;
import eu.mihosoft.vmf.core.InterfaceOnly;
import eu.mihosoft.vmf.core.Model;
import eu.mihosoft.vmf.core.Multiplicity;
import eu.mihosoft.vmf.core.VMFEquals;
import eu.mihosoft.vmf.core.codegen.PortableCapabilities;
import eu.mihosoft.vmf.core.codegen.ResolvedModel;
import eu.mihosoft.vmf.core.io.MemoryResourceSet;
import org.junit.Test;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

@ExternalType(pkgName = "example.hosts")
@Annotation(key = "vmf:python:external-type", value = "\"LOW\" | \"HIGH\"")
interface PyHostLevel {
}

@ExternalType(pkgName = "example.hosts")
@Annotation(key = "vmf:python:external-type", value = "HostImage")
@Annotation(key = "vmf:python:external-module", value = "example.hosts")
interface PyHostImage {
}

@ExternalType(pkgName = "example.hosts")
@Annotation(key = "vmf:python:external-type", value = "object")
interface PyHostDate {
}

@ExternalType(pkgName = "example.hosts")
@Annotation(key = "vmf:python:external-type", value = "not a type")
interface PyHostBroken {
}

interface PyHostedValues {
    @DefaultValue("PyHostLevel.HIGH")
    PyHostLevel getLevel();

    PyHostLevel[] getHistory();

    java.util.UUID getId();

    Object getPayload();

    PyHostImage getImage();

    @DefaultValue("example.Clock.now()")
    @Annotation(key = "vmf:python:bind-default", value = "true")
    PyHostDate getCreatedAt();
}

interface PyHostedBroken {
    PyHostBroken getValue();
}

interface PyHostedMisplacedBinding {
    @DefaultValue("3")
    @Annotation(key = "vmf:python:bind-default", value = "true")
    int getCount();
}

@DelegateTo(className = "example.HostBehavior")
interface PyHostedBehavior {
    @DefaultValue("7")
    int getStart();

    @DelegateTo(className = "example.HostBehavior")
    int add(int amount);

    @DelegateTo(className = "example.HostBehavior")
    int add(int amount, int more);

    @DelegateTo(className = "example.HostBehavior")
    PyHostImage render(PyHostLevel level, Object hint);
}

@InterfaceOnly
interface PyHostedRole {
    String describe();
}

@DelegateTo(className = "example.RoleBehavior")
interface PyHostedRoleImplementation extends PyHostedRole {
    @Override
    String describe();
}

interface PyHostedSameArity {
    @DelegateTo(className = "example.ScaleBehavior")
    int scale(int value);

    @DelegateTo(className = "example.ScaleBehavior")
    Integer scale(Integer value);
}

interface PyHostedPlain {
    String getName();
}

interface PyDefaultSeed {
    String getName();
}

@Immutable
interface PyFrozenSeed {
    String getName();
}

@DelegateTo(className = "example.DefaultsBehavior")
interface PyCollectionDefaults {
    @DefaultValue("java.util.List.of(\"a\", \"b\")")
    @Multiplicity(kind = Multiplicity.Kind.ORDERED_SET)
    List<String> getStages();

    @DefaultValue("java.util.Set.of(2L)")
    Set<Long> getCodes();

    @DefaultValue("java.util.Map.of(\"port\", 80)")
    VMap<String, Integer> getPorts();

    @DefaultValue("java.util.List.of(PyDefaultSeed.newBuilder().withName(\"first\").build())")
    Set<PyDefaultSeed> getSeeds();

    @Multiplicity(upper = 3)
    @DefaultValue("example.Defaults.numbers()")
    @Annotation(key = "vmf:python:bind-default", value = "true")
    List<Integer> getNumbers();
}

@Immutable
interface PyFrozenCollectionDefaults {
    @DefaultValue("java.util.List.of(PyFrozenSeed.newBuilder().withName(\"first\").build())")
    Set<PyFrozenSeed> getSeeds();

    @DefaultValue("java.util.Map.of(4, \"ready\")")
    VMap<Integer, String> getChoices();
}

interface PyLeftRole {
    @DelegateTo(className = "example.Sides")
    int left();
}

interface PyRightRole {
    @DelegateTo(className = "example.Sides")
    int right();
}

interface PyBothRoles extends PyLeftRole, PyRightRole {
}

interface PyPlainCaption {
    String getLabel();
}

interface PyCaption extends PyPlainCaption {
    @Override
    @DelegateTo(className = "example.Caption")
    String toString();
}

interface PyBoundBase {
    @DefaultValue("example.Labels.base()")
    @Annotation(key = "vmf:python:bind-default", value = "true")
    String getLabel();
}

interface PyBoundRedeclaration extends PyBoundBase {
    @Override
    @DefaultValue("example.Labels.derived()")
    @Annotation(key = "vmf:python:bind-default", value = "true")
    String getLabel();
}

interface PyNullableBoundDefault {
    @DefaultValue("example.Defaults.numbers()")
    @Annotation(key = "vmf:python:bind-default", value = "true")
    List<Integer> getNumbers();
}

@VMFEquals(VMFEquals.EqualsType.ALL)
interface PyStructuralEq {
    String getName();
}

interface Mapping {
    String getKey();
}

public class PythonHostBindingsTest {

    @Test
    public void externalTypesDefaultsAndCodecsBecomeModelBindings() throws IOException {
        String source = generate(PyHostLevel.class, PyHostImage.class, PyHostDate.class, PyHostedValues.class);
        assertTrue(source, source.contains("if _vmf_typing.TYPE_CHECKING:\n    from example.hosts import HostImage"));
        assertTrue(source, source.contains("PyHostLevel: _vmf_typing.TypeAlias = _vmf_typing.Literal[\"LOW\", \"HIGH\"]"));
        assertTrue(source, source.contains("self._vmf_value_level = _VMF_ENUM_PyHostLevel_OPT(\"HIGH\")"));
        assertTrue(source, source.contains("PyHostImage: vmf.ExternalCodec[HostImage]"));
        assertTrue(source, source.contains("created_at: _vmf_typing.Callable[[], object | None]"));
        assertTrue(source, source.contains("_vmf_bindings.get(\"defaults.PyHostedValues.created_at\")()"));
        assertTrue(source, source.contains("(\"externals.PyHostDate\", \"externals.PyHostImage\", \"defaults.PyHostedValues.created_at\")"));
        assertTrue(source, source.contains("def install_model_bindings(bindings: ModelBindings | _vmf_collections_abc.Mapping[str, _vmf_typing.Any]) -> None:"));
        assertTrue(source, source.contains("next_val = vmf.canonical_uuid(value, True)"));
        assertTrue(source, source.contains("scalar_type=\"uuid\""));
        assertTrue(source, source.contains("scalar_type=\"object\""));
        assertTrue(source, source.contains("literals=(\"LOW\", \"HIGH\"), write_null=True"));
    }

    @Test
    public void modelsWithoutHostCodeGenerateNoBindings() throws IOException {
        String source = generate(PyHostedPlain.class);
        assertFalse(source.contains("ModelBindings"));
        assertFalse(source.contains("install_model_bindings"));
    }

    @Test
    public void delegatedMethodsCallThePerObjectBehavior() throws IOException {
        String source = generate(PyHostLevel.class, PyHostImage.class, PyHostedBehavior.class);
        assertTrue(source, source.contains("class PyHostedBehaviorBehavior(_vmf_typing.Protocol):"));
        assertTrue(source, source.contains("def on_py_hosted_behavior_instantiated(self, caller: PyHostedBehavior) -> None: ..."));
        assertTrue(source, source.contains("def render(self, caller: PyHostedBehavior, arg0: PyHostLevel | None, arg1: _vmf_typing.Any) -> HostImage | None: ..."));
        assertTrue(source, source.contains("PyHostedBehavior: _vmf_typing.Callable[[], PyHostedBehaviorBehavior]"));
        // Hook runs before defaults.
        int hook = source.indexOf("on_py_hosted_behavior_instantiated");
        int callHook = source.indexOf("_vmf_hook(self)");
        int defaults = source.indexOf("self._vmf_apply_defaults()");
        assertTrue(hook > 0 && callHook > 0 && defaults > callHook);
        assertTrue(source, source.contains("self._vmf_value_start = vmf.check_int32(7, False)"));
        // Overloads with distinct arity share one method with @overload typing.
        assertTrue(source, source.contains("@_vmf_typing.overload\n    def add(self, arg0: int, arg1: int) -> int: ..."));
        assertTrue(source, source.contains("if len(args) == 2:"));
        assertTrue(source, source.contains("def replace_behavior(self, behavior: PyHostedBehaviorBehavior) -> None:"));
        assertTrue(source, source.contains("vmf.declare_behavior(PyHostedBehavior, (\"add\", \"render\"))"));
    }

    @Test
    public void interfaceOnlyMethodsWithoutBindingThrowUnlessReplaced() throws IOException {
        String source = generate(PyHostedRole.class, PyHostedRoleImplementation.class);
        assertTrue(source, source.contains("vmf.unbound_behavior(\"PyHostedRole.describe\")"));
        assertTrue(source, source.contains("def describe(self) -> str | None:"));
        assertTrue(source, source.contains("PyHostedRoleImplementation: _vmf_typing.Callable[[], PyHostedRoleImplementationBehavior]"));
        assertFalse(source, source.contains("PyHostedRole: _vmf_typing.Callable"));
    }

    @Test
    public void collectionDefaultsReplaceWhatTheHookAdded() throws IOException {
        String source = generate(PyDefaultSeed.class, PyCollectionDefaults.class);
        assertTrue(source, source.contains("self.stages.clear()\n        self.stages.add_all((\"a\", \"b\"))"));
        assertTrue(source, source.contains("self.codes.add_all((2,))"));
        assertTrue(source, source.contains("self.ports.put_all(((\"port\", 80),))"));
        assertTrue(source, source.contains("self.seeds.add(PyDefaultSeed(name=\"first\"))"));
        assertTrue(source, source.contains("self.numbers.add_all(_vmf_bindings.get(\"defaults.PyCollectionDefaults.numbers\")())"));
        assertTrue(source, source.contains("numbers: _vmf_typing.Callable[[], _vmf_collections_abc.Iterable[int]]"));
        assertTrue(source, source.contains("model_type=lambda: PyDefaultSeed, has_default=True"));

        String frozen = generate(PyFrozenSeed.class, PyFrozenCollectionDefaults.class);
        assertTrue(frozen, frozen.contains("((PyFrozenSeed(name=\"first\"),) if seeds is vmf.UNSET else seeds)"));
        assertTrue(frozen, frozen.contains("(((4, \"ready\"),) if choices is vmf.UNSET else choices)"));
    }

    @Test
    public void aRedeclaredBoundDefaultEvaluatesOnlyTheEffectiveBinding() throws IOException {
        String source = generate(PyBoundBase.class, PyBoundRedeclaration.class);
        int derived = source.indexOf("class PyBoundRedeclaration(");
        String body = source.substring(derived);
        assertTrue(body, body.contains("defaults.PyBoundRedeclaration.label"));
        assertFalse(body, body.contains("defaults.PyBoundBase.label"));
    }

    @Test
    public void classesSupportMultipleInheritanceDelegatedToStringAndEqualityModes() throws IOException {
        String source = generate(PyLeftRole.class, PyRightRole.class, PyBothRoles.class);
        assertTrue(source, source.contains("class PyBothRoles(PyLeftRole, PyRightRole):"));
        assertTrue(source, source.contains("def replace_behavior(self, behavior: _vmf_typing.Any) -> None:"));

        String caption = generate(PyPlainCaption.class, PyCaption.class);
        assertTrue(caption, caption.contains("def __str__(self) -> str:"));
        assertTrue(caption, caption.contains(".to_string(self)"));
        assertTrue(caption, caption.contains("vmf.declare_behavior(PyCaption, (\"to_string\",))"));

        String structural = generate(PyStructuralEq.class);
        assertTrue(structural, structural.contains("_vmf_equality_mode: _vmf_typing.ClassVar[vmf.EqualityMode] = \"all\""));
        assertTrue(structural, structural.contains("return vmf.model_equals(self, other, ModelSnapshot.registry)"));
        assertTrue(structural, structural.contains("return vmf.model_hash_code(self, ModelSnapshot.registry)"));

        String mappingModel = generate(Mapping.class);
        assertTrue(mappingModel, mappingModel.contains("class Mapping(_vmf_abc.ABC):"));
    }

    @Test
    public void rejectsWhatPythonCannotBind() {
        var sameArity = assertThrows(IllegalArgumentException.class,
                () -> PortableCapabilities.validatePython(model(PyHostedSameArity.class)));
        assertTrue(sameArity.getMessage().contains("PyHostedSameArity.scale needs overloads that differ in their number"));

        var broken = assertThrows(IllegalArgumentException.class,
                () -> PortableCapabilities.validatePython(model(PyHostBroken.class, PyHostedBroken.class)));
        assertTrue(broken.getMessage().contains("PyHostedBroken.value maps example.hosts.PyHostBroken to 'not a type'"));

        var misplaced = assertThrows(IllegalArgumentException.class,
                () -> PortableCapabilities.validatePython(model(PyHostedMisplacedBinding.class)));
        assertTrue(misplaced.getMessage().contains("PyHostedMisplacedBinding.count needs a non-literal @DefaultValue"));

        var nullable = assertThrows(IllegalArgumentException.class,
                () -> PortableCapabilities.validatePython(model(PyNullableBoundDefault.class)));
        assertTrue(nullable.getMessage(), nullable.getMessage().contains("PyNullableBoundDefault.numbers needs a"
                + " non-literal @DefaultValue of a scalar, a list or set of non-null portable scalars"));
    }

    private static String generate(Class<?>... declarations) throws IOException {
        var output = new MemoryResourceSet();
        VMF.generate(GenerationTarget.PYTHON, output, declarations);
        return output.getMemSet().elements().nextElement().asString();
    }

    private static ResolvedModel model(Class<?>... declarations) {
        return ResolvedModel.from(Model.newInstance(declarations), declarations);
    }
}
