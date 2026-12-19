namespace Mihosoft.Vmf.Runtime;

/// <summary>Initializes a model when only its reflected declaration is known.</summary>
public interface IModelBuilder
{
    /// <summary>Use an exact logical property name and the native value accepted by its generated builder.</summary>
    IModelBuilder With(string property, object? value);

    /// <summary>Creates a fresh instance using the generated builder.</summary>
    object Build();

    /// <summary>Checks an erased input before calling a strongly typed builder method.</summary>
    protected static T Input<T>(string property, object? value) =>
        value is T typed ? typed : value is null && default(T) is null ? default!
            : throw new ArgumentException($"Expected {typeof(T)} for '{property}'.", nameof(value));
}

/// <summary>Builds a model. A generated parent builder can defer this call until it builds the parent.</summary>
public interface IModelBuilder<out T>
{
    T Build();
}
