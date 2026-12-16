using System.Diagnostics.CodeAnalysis;
using System.Reflection;
using System.Runtime.ExceptionServices;

namespace Mihosoft.Vmf.Runtime;

/// <summary>Marks an entry point for a delegated operation in a generated model.</summary>
[AttributeUsage(AttributeTargets.Method, Inherited = false)]
public sealed class ModelOperationAttribute(string name) : Attribute
{
    public string Name { get; } = name;
}

/// <summary>One effective model operation, including its closed CLR signature.</summary>
public sealed class ModelMethod
{
    private readonly Type owner;
    private readonly MethodInfo method;

    private ModelMethod(Type owner, MethodInfo method, string name)
    {
        this.owner = owner;
        this.method = method;
        Name = name;
        var parameters = method.GetParameters();
        ArgumentTypes = Array.AsReadOnly(parameters.Select(p => p.ParameterType).ToArray());
        IsVarArgs = parameters.LastOrDefault()?.IsDefined(typeof(ParamArrayAttribute)) == true;
    }

    internal const string ReflectionRequirement =
        "Discovering model operations needs public and private methods on every generated base type.";

    [RequiresUnreferencedCode(ReflectionRequirement)]
    internal static IReadOnlyList<ModelMethod> Discover(Type owner)
    {
        // An immutable subtype can implement the same explicit interface slot again.
        // Walk from the concrete type up so the most specific implementation wins.
        var methods = new List<ModelMethod>();
        const BindingFlags flags = BindingFlags.Instance | BindingFlags.Public
            | BindingFlags.NonPublic | BindingFlags.DeclaredOnly;
        for (Type? current = owner; current != null && current != typeof(object); current = current.BaseType)
        {
            foreach (var entry in current.GetMethods(flags))
            {
                if (entry.GetCustomAttribute<ModelOperationAttribute>() is not { } operation) continue;
                var method = new ModelMethod(owner, entry, operation.Name);
                if (!methods.Any(m => m.Name == method.Name && m.ArgumentTypes.SequenceEqual(method.ArgumentTypes)))
                    methods.Add(method);
            }
        }
        return Array.AsReadOnly(methods.OrderBy(m => m.Name, StringComparer.Ordinal)
            .ThenBy(m => m.method.ToString(), StringComparer.Ordinal).ToArray());
    }

    public string Name { get; }
    public Type ReturnType => method.ReturnType;
    public IReadOnlyList<Type> ArgumentTypes { get; }
    public bool IsVarArgs { get; }

    /// <summary>Dispatch through the generated method, including the receiver's current behavior.</summary>
    public object? Invoke(object receiver, params object?[] arguments) => InvokeArguments(receiver, arguments);

    /// <summary>Pass each array as a single argument without params expansion.</summary>
    public object? InvokeArguments(object receiver, IReadOnlyList<object?> arguments)
    {
        if (!owner.IsInstanceOfType(receiver))
            throw new ArgumentException($"Expected a {owner} model object for {Name}.", nameof(receiver));
        ArgumentNullException.ThrowIfNull(arguments);
        var count = ArgumentTypes.Count;
        var fixedCount = IsVarArgs ? count - 1 : count;
        if (arguments.Count < fixedCount || !IsVarArgs && arguments.Count != count)
            throw new ArgumentException($"Invalid argument count for {Name}.", nameof(arguments));
        var values = new object?[count];
        for (var i = 0; i < fixedCount; i++)
            values[i] = Check(ArgumentTypes[i], arguments[i]);
        if (IsVarArgs)
        {
            var array = ArgumentTypes[^1];
            if (arguments.Count == count && (arguments[^1] is null || array.IsInstanceOfType(arguments[^1])))
                values[^1] = arguments[^1];
            else
            {
                var item = array.GetElementType()!;
                var tail = Array.CreateInstanceFromArrayType(array, arguments.Count - fixedCount);
                for (var i = fixedCount; i < arguments.Count; i++)
                    tail.SetValue(Check(item, arguments[i]), i - fixedCount);
                values[^1] = tail;
            }
        }
        try { return method.Invoke(receiver, values); }
        catch (TargetInvocationException failure) when (failure.InnerException != null)
        {
            ExceptionDispatchInfo.Capture(failure.InnerException).Throw();
            throw;
        }
    }

    private object? Check(Type type, object? value)
    {
        if (type.IsInstanceOfType(value)
            || value == null && (!type.IsValueType || Nullable.GetUnderlyingType(type) != null)) return value;
        throw new ArgumentException($"Expected {type} for {Name}.");
    }
}
