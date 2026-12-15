using Mihosoft.Vmf.Runtime;

namespace Mihosoft.Vmf.Query;

/// <summary>Starts a query over a root and its containment descendants.</summary>
public static class ModelQuery
{
    public static ModelQuery<T> From<T>(object root, ModelReflectionRegistry reflection) where T : class
    {
        ArgumentNullException.ThrowIfNull(reflection);
        var model = reflection.Reflect(root);
        if (model.IsReadOnly && !model.IsImmutable)
            throw new ArgumentException("A read-only view does not observe its descendants.", nameof(root));
        if (typeof(IReadOnlyModelView).IsAssignableFrom(typeof(T))
            && !typeof(IModelLinkAccess).IsAssignableFrom(typeof(T)))
            throw new ArgumentException("Select the generated model type instead of its read-only view.", nameof(T));
        return new(root, reflection, model.IsImmutable);
    }
}

/// <summary>
/// An immutable definition with an optional filter and one independent warning rule.
/// Each predicate must depend only on the supplied property value and leave the graph unchanged.
/// </summary>
public sealed class ModelQuery<T> where T : class
{
    internal sealed record Condition(Func<ModelChange, bool> Matches, Func<T, bool> Test);
    internal sealed record Rule(Condition Condition, string Property, string Code, string Message);

    internal object Root { get; }
    internal ModelReflectionRegistry Reflection { get; }
    internal bool Immutable { get; }
    internal Condition? Filter { get; }
    internal Rule? Warning { get; }

    internal ModelQuery(object root, ModelReflectionRegistry reflection, bool immutable,
        Condition? filter = null, Rule? warning = null)
    {
        Root = root;
        Reflection = reflection;
        Immutable = immutable;
        Filter = filter;
        Warning = warning;
    }

    public ModelQuery<T> Where<TValue>(ModelPropertyDescriptor<T, TValue> property, Func<TValue, bool> predicate)
    {
        if (Filter is not null) throw new InvalidOperationException("The query already has a filter.");
        return new(Root, Reflection, Immutable, Bind(property, predicate), Warning);
    }

    /// <summary>Checks every candidate of type T, including those outside the filtered result.</summary>
    public ModelQuery<T> WarnWhen<TValue>(ModelPropertyDescriptor<T, TValue> property,
        Func<TValue, bool> predicate, string code, string message)
    {
        if (Warning is not null) throw new InvalidOperationException("The query already has a warning rule.");
        ArgumentException.ThrowIfNullOrWhiteSpace(code);
        ArgumentNullException.ThrowIfNull(message);
        return new(Root, Reflection, Immutable, Filter, new(Bind(property, predicate), property.Name, code, message));
    }

    private static Condition Bind<TValue>(ModelPropertyDescriptor<T, TValue> property, Func<TValue, bool> predicate)
    {
        ArgumentNullException.ThrowIfNull(property);
        ArgumentNullException.ThrowIfNull(predicate);
        return new(property.Matches, item => predicate(property.Get(item)));
    }

    /// <summary>Evaluates the initial result and follows the selected root until disposed.</summary>
    public LiveQuery<T> Observe() => new(this);
}

/// <summary>Net changes by identity. Removals use the previous traversal order, additions the current one.</summary>
public sealed record QueryDelta<T>(IReadOnlyList<T> Added, IReadOnlyList<T> Removed, bool IssuesChanged)
    where T : class;
