# Creating models through reflection

An editor can offer a list of model types and let the user choose which one to add.
Use the selected type's factory for a fresh object with defaults, or its builder to supply
initial values. This also works for immutable types. A type obtained from a read-only
view describes the underlying declaration. Creating another object leaves the original
object and the view unchanged.

## Java

This example uses the [Workshop model](../examples/csharp-workshop/README.md).
The first line can also use a concrete type from `workshop.vmf().reflect().allTypes()`
or a single model-valued property's `getType()`.

```java
var type = Station.type();
if (type.canInstantiate()) {
    var blank = type.newInstance();
    var station = type.newBuilder().with("name", "Assembly").build();
    var another = station.vmf().reflect().newInstance();
}
```

The general results are `VObject` and `Builder`. For mutable types, direct creation calls
the generated `newInstance()`. Immutable types use `newBuilder().build()`. Both
`Type` and `Reflect` expose the two operations.

For current models, `Type.reflect()` caches the generated declaration without running
a construction hook. Earlier runtimes built a prototype on first lookup, which could
run the hook. Models generated without static metadata still use the prototype path.

## C#

```csharp
var type = ModelSnapshot.TypeCatalog.Find(typeof(Station));
if (type is { CanInstantiate: true })
{
    var blank = type.NewInstance();
    var station = type.NewBuilder().With("name", "Assembly").Build();
}
```

The catalog can also find a declaration by qualified model name or use `TypeOf(instance)`.
The builder implements `IModelBuilder` and dispatches to the generated `With…` methods.
The public result type is `object`. A named concrete specialization is constructible
even when its generic base is interface-only.

## TypeScript

```ts
import { modelTypeOf } from "@mihosoft/vmf-runtime";

const type = modelTypeOf(Station);
if (type.canInstantiate) {
    const blank = type.newInstance();
    const station = type.newBuilder().with("name", "Assembly").build();
}
```

Passing a generated class retains the static result type. Passing an instance or
read-only view selects its concrete runtime type. The builder uses the generated
constructor, setters and collection operations.

## Python

```python
from vmf_runtime import model_type_of

declaration = model_type_of(Station)
if declaration.can_instantiate:
    blank = declaration.new_instance()
    station = declaration.new_builder().with_value("name", "Assembly").build()
```

An instance or read-only view works too. The builder maps logical property names to
the Python keyword arguments of the generated constructor.

## Initial values and limits

- Use the exact, case-sensitive VMF property name, such as `name` even when the CLR
  property is `Name`. Serialization aliases are not builder inputs.
- Supply native values accepted by the generated builder or constructor. For a list
  of model objects, supply the objects themselves. Their identities, opposites and
  normal reparenting rules apply when the model is built.
- Omitted inputs follow the generated defaults. Explicit null values are supported
  where the property allows them. Direct creation never copies the current state
  of the object through which you found the type.
- Interface-only declarations cannot be built. Scalar and collection property types
  are not model factories. Use a concrete generated type for model elements.
- Use matching 0.5.1-SNAPSHOT runtimes and regenerate Java and C# models. Older Java
  builders lack named initialization, and older .NET catalogs lack factories.

## Verification

Run `./gradlew :vmf:verifyPortableContract :vmf:verifyPythonWorkshop` from the repository
root, or use `gradlew.bat` on Windows. The [shared scenarios](../conformance/portable/scenarios/reflection.json)
test the [F4 and F5 rules](../conformance/portable/CONTRACT.md#reflection-optional).
The four Workshop writers build a site with two workshops, move a station between
them, and exchange the result while preserving the original favorite reference.
