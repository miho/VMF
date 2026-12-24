namespace Mihosoft.Vmf.Runtime;

/// <summary>Guards used by generated implementations, including lazy host factories.</summary>
[System.ComponentModel.EditorBrowsable(System.ComponentModel.EditorBrowsableState.Never)]
public static class ModelBehavior
{
    public static T Query<T>(Func<T> body) => AtomicEdits.Query(body);

    public static void RequireReplaceable(bool fixedBinding)
    {
        AtomicEdits.RequireIdle();
        if (fixedBinding) throw new InvalidOperationException("The behavior of a type with delegated queries is fixed.");
    }
}
