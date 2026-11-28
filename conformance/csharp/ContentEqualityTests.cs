using Eu.Mihosoft.Vmf.Conformance.Equality;
using Eu.Mihosoft.Vmf.Conformance.Values;
using Xunit;
using EqualityModels = Eu.Mihosoft.Vmf.Conformance.Equality.ModelSnapshot;
using ValueModels = Eu.Mihosoft.Vmf.Conformance.Values.ModelSnapshot;

namespace Vmf.CSharp.Conformance;

public sealed class ContentEqualityTests
{
    private static readonly double NegativeZero = BitConverter.Int64BitsToDouble(long.MinValue);

    [Fact]
    public void ClrEqualityPoliciesUseContentOnlyForOptedInTypes()
    {
        var identity = new EqualityIdentity { Name = "match" };
        var otherIdentity = new EqualityIdentity { Name = "match" };
        Assert.True(identity.Equals(identity));
        Assert.False(identity.Equals(otherIdentity));
        var identityView = identity.AsReadOnly();
        Assert.False(identity.Equals(identityView));
        Assert.False(identityView.Equals(identity));
        Assert.True(identityView.Equals(identityView));
        Assert.True(EqualityModels.Reflection.ContentEquals(identityView, identity));
        Assert.Equal(identity.ContentHashCode(), EqualityModels.Reflection.ContentHashCode(identityView));
        Assert.True(identity.ContentEquals(otherIdentity));
        Assert.Equal(identity.ContentHashCode(), otherIdentity.ContentHashCode());

        var first = new EqualityNode { Name = "root", External = identity, Note = "ignored first" };
        var second = new EqualityNode { Name = "root", External = otherIdentity, Note = "ignored second" };
        AssertEquivalent(first, second);
        Assert.True(Assert.IsAssignableFrom<IEquatable<EqualityNode>>(first).Equals(second));
        Assert.False(first.Equals(new object()));
        Assert.False(first.Equals((object?)null));
        Assert.False(first.ContentEquals(new object()));
        Assert.False(first.ContentEquals(null));
        Assert.False(new HashSet<EqualityNode> { first }.Add(second));

        otherIdentity.Name = "changed";
        Assert.False(first.Equals(second));
        Assert.False(first.ContentEquals(second));
    }

    [Fact]
    public void CyclicEqualityAndHashAreStableWhenEquivalentStatesHaveDifferentIdentityCounts()
    {
        var self = new EqualityNode { Name = "cycle" };
        self.Next = self;
        self.Members.Add(self);
        var head = new EqualityNode { Name = "cycle" };
        var tail = new EqualityNode { Name = "cycle" };
        head.Next = tail;
        tail.Next = head;
        head.Members.Add(tail);
        tail.Members.Add(head);
        AssertEquivalent(self, head);
        Assert.False(new HashSet<EqualityNode> { self }.Add(head));

        tail.Name = "changed";
        Assert.False(self.Equals(head));
        Assert.False(head.ContentEquals(self));
    }

    [Fact]
    public void DeepAcyclicContentCanBeComparedWithoutGrowingTheCallStack()
    {
        var left = new EqualityNode();
        var right = new EqualityNode();
        var first = left;
        var second = right;
        for (int index = 0; index < 20_000; index++)
        {
            var firstNext = new EqualityNode();
            var secondNext = new EqualityNode();
            switch (index % 3)
            {
                case 0:
                    first.Next = firstNext;
                    second.Next = secondNext;
                    break;
                case 1:
                    first.Links.AddRange([null, firstNext]);
                    second.Links.AddRange([null, secondNext]);
                    break;
                default:
                    first.Members.Add(firstNext);
                    second.Members.Add(secondNext);
                    break;
            }
            first = firstNext;
            second = secondNext;
        }
        AssertEquivalent(left, right);
        second.Name = "different leaf";
        Assert.False(left.ContentEquals(right));
    }

    [Fact]
    public void DeepUnorderedCyclesUseStructuralMembersAfterUnmatchedCandidates()
    {
        var left = new EqualityNode { Name = "unordered root" };
        var right = new EqualityNode { Name = "unordered root" };
        var first = left;
        var second = right;
        for (int index = 0; index < 180; index++)
        {
            var firstNext = new EqualityNode();
            var secondNext = new EqualityNode();
            first.Members.Add(firstNext);
            second.Members.Add(secondNext);
            first = firstNext;
            second = secondNext;
        }
        var leftOne = new EqualityNode { Name = "candidate", Reading = 1, Next = left };
        var leftTwo = new EqualityNode { Name = "candidate", Reading = 2, Next = left };
        var rightOne = new EqualityNode { Name = "candidate", Reading = 1, Next = right };
        var rightTwo = new EqualityNode { Name = "candidate", Reading = 2, Next = right };
        first.Members.AddRange([leftOne, leftTwo]);
        second.Members.AddRange([rightTwo, rightOne]);

        AssertEquivalent(left, right);
        rightOne.Reading = 3;
        Assert.False(left.ContentEquals(right));
        Assert.False(right.ContentEquals(left));
        rightOne.Reading = 1;
        AssertEquivalent(left, right);
    }

    private static void AssertEquivalent(EqualityNode left, EqualityNode right)
    {
        Assert.True(left.ContentEquals(right));
        Assert.True(right.ContentEquals(left));
        Assert.True(left.Equals(right));
        Assert.True(right.Equals(left));
        Assert.Equal(left.ContentHashCode(), right.ContentHashCode());
        Assert.Equal(left.GetHashCode(), right.GetHashCode());
    }
}
