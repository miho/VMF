# Calling delegated methods through reflection

An editor can list operations on a selected model object, inspect their arguments and
invoke one by its logical name. The examples below use the same [Counter declaration](../conformance/portable/models/eu/mihosoft/vmf/portable/delegation/vmfmodel/Delegation.java)
and its default behavior. Use the same generator and runtime version and regenerate the
models. Operation metadata is available from 0.6.0.

In 0.7, a [delegated query](observing-models.md#read-a-delegated-query) can
read tentative values in an atomic edit. Declare `query = true` only for
synchronous, side-effect-free methods. Reflective invocation uses the
same guards as a direct call. A mutating method such as a counter increment
still makes that model ineligible for atomic editing.

## Java

```java
var counter = Counter.newInstance();
var reflect = counter.vmf().reflect();
var sum = reflect.methodByName("sum").orElseThrow();

var result = sum.invoke(2, 3, 5);                         // 10
var label = reflect.method("label", String.class).orElseThrow();
var text = label.invoke("x");                             // "x:hooked"
var pick = reflect.methodByName("labelAt").orElseThrow();
var selected = pick.invoke(java.util.List.of("a", "b"), new int[]{1}); // "b"
```

`methods()` lists effective operations. `methodsByName(name)` returns all overloads.
`methodByName(name)` returns an empty optional if absent and rejects an ambiguous name.
Use `method(name, parameterClasses...)` for exact lookup, including `int.class` versus
`Integer.class`, or no parameter classes for a zero-argument overload.

`getReturnType()` and `getArgumentTypes()` preserve generic type arguments and array
dimensions as Java reflection types. For a parameter such as `Holder<Entry>[]`, look up
the signature with `Holder[].class`. Use `isVarArgs()` to distinguish `int...` from
`int[]`. For one reference array argument, use `invoke((Object) array)` or
`invokeArguments(java.util.Collections.singletonList(array))` to avoid Java varargs expansion.

A method obtained from `Counter.type().reflect()` or a read-only view has
`canInvoke() == false`. Look it up on the object to bind the receiver. An immutable value
can invoke its own operations through reflection while its generated data interface stays
unchanged. For mutable models, `reflect.behavior()` gives access to the same per-object
replacement as `counter.vmf().behavior()`. Previously resolved methods see a new binding
on their next call.

## C#

```csharp
var counter = new Counter();
var type = ModelSnapshot.TypeCatalog.TypeOf(counter)!;
var sum = type.FindMethod("sum")!;
var result = sum.Invoke(counter, 2, 3, 5);                 // 10
var label = type.FindMethod("label", typeof(string))!;
var text = label.Invoke(counter, "x");                     // "x:hooked"
```

Use `Methods` to list operations and `ReturnType`, `ArgumentTypes` and `IsVarArgs` to
inspect their CLR signatures. `FindMethod(name)` returns null for an unknown name and
rejects an overload. Supply CLR parameter types, or `Type.EmptyTypes` for a zero-argument
overload. For a single reference array argument, use `InvokeArguments(counter, [array])`.

## TypeScript

```ts
import { modelTypeOf } from "@mihosoft/vmf-runtime";

const type = modelTypeOf(counter);
const result = type.method("sum")!.invoke(counter, 2, 3, 5);
const text = type.method("label", 1)!.invoke(counter, "x");
```

`type.methods` lists the generated operations. Each entry exposes `returnType`,
`argumentTypes` and `isVarArgs`. Type names describe the generated TypeScript signature.

## Python

```python
from vmf_runtime import model_type_of

declaration = model_type_of(counter)
result = declaration.method("sum").invoke(counter, 2, 3, 5)
text = declaration.method("label", 1).invoke(counter, "x")
```

`declaration.methods` lists the generated operations. Each entry exposes `return_type`,
`argument_types` and `is_var_args`. Look up `labelAt` by its model name even though
the generated Python member is `label_at`. A variadic parameter describes one item.

## Shared rules and limits

- Only delegated instance operations appear. Construction hooks, property accessors,
  static helpers and compiler bridges are excluded. Read-only views allow inspection
  and reject invocation. On targets with a separate receiver, pass the actual model object.
- The generated method selects the current per-object behavior, including inherited
  or rebound methods. Behavior replacement applies to the whole object. Calls can edit
  the object and emit its usual events.
- Use native argument values. A typed `java.util.List<T>` input takes a Java list,
  a C# `IList<T>` using the mapped element type, a TypeScript array or a Python sequence.
  For portable lists, choose a supported scalar or a non-generic model as the element
  type. Nested lists and lists of applied types such as `List<Holder<Entry>>` fall
  outside the shared contract. A regular array is one argument. Pass variable
  arguments as individual values.
- TypeScript and Python select overloads by argument count and reject ambiguous names.
  Their generators require distinct counts for overloads. Runtime value checks follow
  the generated method. The type names in metadata do not perform conversions.
- The generator supports closed type applications where the target supports their
  component types. Raw collection inputs and method signatures with free type variables
  are unsupported. Java generic arguments remain subject to JVM erasure at invocation.

The [F6 and F7 rules](../conformance/portable/CONTRACT.md#reflection-optional) and
[shared scenarios](../conformance/portable/scenarios/reflection.json) cover these examples.
Run `./gradlew :vmf:verifyPortableContract :vmf:verifyCSharpConformance` for the
cross-language and native tests.
