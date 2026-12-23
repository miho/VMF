using System.Collections;
using System.Globalization;
using System.Numerics;
using System.Reflection;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Mihosoft.Vmf.Runtime;

namespace Vmf.Portable;

/// <summary>Runs the portable VMF scenarios (see conformance/portable/README.md) against the generated C# code.</summary>
/// <remarks>
/// Usage: <c>PortableRunner &lt;scenarios-dir&gt; &lt;unsupported-models&gt; &lt;expected-failures&gt; &lt;results.json&gt; [filter]</c>.
/// Step semantics, output and exit code mirror conformance/portable/java/PortableRunner.java.
/// </remarks>
public static class PortableRunner
{
    internal const string Target = "csharp";
    internal const string BaseNamespace = "Eu.Mihosoft.Vmf.Portable.";

    private static readonly HashSet<string> Capabilities = new(StringComparer.Ordinal)
    {
        "core", "views", "events", "history", "reflection", "equality-modes", "json", "validation", "collections",
        "externals", "behavior", "traversal", "protobuf",
    };

    /// <summary>Modules that do not apply to the language, with the reason.</summary>
    private static readonly Dictionary<string, string> NotApplicable = new(StringComparer.Ordinal)
    {
        ["identity-equality"] = "C#'s Equals and GetHashCode follow the declared mode (N2)",
    };

    public static int Main(string[] args)
    {
        AtomicChecks.Check();
        if (args is ["--protobuf", var directory, var vectors, var producer])
        {
            ProtobufChecks.Run(directory, vectors, producer == "cpp");
            return 0;
        }
        string scenarios = args[0];
        var unsupported = ReadUnsupported(args[1]);
        var expectedFailures = ReadExpectedFailures(args[2]);
        string resultsFile = args[3];
        string filter = args.Length > 4 ? args[4] : "";

        var files = Directory.GetFiles(scenarios, "*.json").OrderBy(file => file, StringComparer.Ordinal).ToList();
        var results = new List<Result>();
        var ids = new HashSet<string>(StringComparer.Ordinal);
        foreach (string file in files)
        {
            var root = JsonNode.Parse(File.ReadAllText(file))!.AsObject();
            string stem = Path.GetFileNameWithoutExtension(file);
            foreach (var entry in root["scenarios"]?.AsArray() ?? new JsonArray())
            {
                var scenario = entry!.AsObject();
                string id = stem + "/" + Json.Text(scenario["id"]);
                if (!ids.Add(id))
                {
                    throw new InvalidOperationException("Duplicate scenario id " + id);
                }
                if (filter.Length > 0 && !id.Contains(filter, StringComparison.Ordinal))
                {
                    continue;
                }
                string model = scenario.ContainsKey("model") ? Json.Text(scenario["model"]) : Json.Text(root["model"]);
                var requires = (scenario["requires"]?.AsArray() ?? new JsonArray()).Select(node => Json.Text(node)).ToList();
                string module = requires.Count == 0 ? "core" : string.Join("+", requires);
                var result = new Result(id, module);
                string? inapplicable = requires.FirstOrDefault(NotApplicable.ContainsKey);
                if (inapplicable is not null)
                {
                    result.Status = "skipped";
                    result.Message = inapplicable + " does not apply: " + NotApplicable[inapplicable];
                }
                else if (!requires.All(Capabilities.Contains))
                {
                    result.Status = "skipped";
                    result.Message = "target does not claim [" + string.Join(", ", requires) + "]";
                }
                else if (unsupported.TryGetValue(model, out string? reason))
                {
                    result.Status = "failed";
                    result.Message = "model '" + model + "' was not generated: " + reason;
                }
                else
                {
                    try
                    {
                        var execution = new Execution(model);
                        execution.Run(scenario["steps"]?.AsArray() ?? new JsonArray());
                        if (execution.Documents.Count > 0) result.Documents = JsonSerializer.SerializeToNode(execution.Documents);
                        result.Status = "passed";
                    }
                    catch (Exception error)
                    {
                        result.Status = "failed";
                        result.Message = Describe(error);
                    }
                }
                results.Add(result);
            }
        }
        return Report(results, expectedFailures, resultsFile) ? 0 : 1;
    }

    // ------------------------------------------------------------------------------------------------ reporting

    private sealed class Result(string id, string module)
    {
        public string Id { get; } = id;
        public string Module { get; } = module;
        public string Status { get; set; } = "";
        public string Message { get; set; } = "";
        public JsonNode? Documents { get; set; }
    }

    private static bool Report(List<Result> results, Dictionary<string, string> expectedFailures, string file)
    {
        var unexpectedFailures = new List<string>();
        var unexpectedPasses = new List<string>();
        var modules = new SortedDictionary<string, int[]>(StringComparer.Ordinal);
        int passed = 0, failed = 0, expected = 0, skipped = 0;
        var json = new JsonArray();
        foreach (var result in results)
        {
            if (!modules.TryGetValue(result.Module, out int[]? counts))
            {
                modules[result.Module] = counts = new int[3];
            }
            bool known = expectedFailures.ContainsKey(result.Id);
            switch (result.Status)
            {
                case "passed":
                    passed++;
                    counts[0]++;
                    if (known) unexpectedPasses.Add(result.Id);
                    break;
                case "failed":
                    failed++;
                    counts[1]++;
                    if (known) expected++;
                    else unexpectedFailures.Add(result.Id + ": " + result.Message);
                    break;
                default:
                    skipped++;
                    counts[2]++;
                    break;
            }
            var entry = new JsonObject
            {
                ["id"] = result.Id,
                ["module"] = result.Module,
                ["status"] = result.Status,
                ["expectedFailure"] = known,
                ["message"] = result.Message,
            };
            if (result.Documents is not null) entry["documents"] = result.Documents;
            json.Add(entry);
        }
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(file))!);
        File.WriteAllText(file, json.ToJsonString(new JsonSerializerOptions
        {
            WriteIndented = true,
            Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
        }));

        foreach (var result in results.Where(result => result.Status == "failed"))
        {
            Console.WriteLine("  FAIL " + result.Id + (expectedFailures.ContainsKey(result.Id) ? " (expected)" : "")
                + ": " + result.Message);
        }
        Console.WriteLine();
        Console.WriteLine(Target + " portable scenarios by module (passed/failed/skipped):");
        foreach (var (module, counts) in modules)
        {
            Console.WriteLine("  " + module + ": " + counts[0] + "/" + counts[1] + "/" + counts[2]);
        }
        int run = passed + failed;
        Console.WriteLine(Target + ": " + passed + " of " + run + " passed, " + failed + " failed (" + expected
            + " expected), " + skipped + " skipped");
        foreach (string id in unexpectedPasses)
        {
            Console.WriteLine("UNEXPECTED PASS (remove from expected failures): " + id);
        }
        foreach (string failure in unexpectedFailures)
        {
            Console.WriteLine("UNEXPECTED FAILURE: " + failure);
        }
        return unexpectedFailures.Count == 0 && unexpectedPasses.Count == 0;
    }

    private static Dictionary<string, string> ReadUnsupported(string file)
    {
        var models = new Dictionary<string, string>(StringComparer.Ordinal);
        if (File.Exists(file))
        {
            foreach (string line in File.ReadAllLines(file))
            {
                int tab = line.IndexOf('\t');
                if (tab > 0)
                {
                    models[line[..tab]] = line[(tab + 1)..];
                }
            }
        }
        return models;
    }

    private static Dictionary<string, string> ReadExpectedFailures(string file)
    {
        var failures = new Dictionary<string, string>(StringComparer.Ordinal);
        if (File.Exists(file))
        {
            foreach (string line in File.ReadAllLines(file))
            {
                string trimmed = line.Trim();
                if (trimmed.Length == 0 || trimmed.StartsWith('#'))
                {
                    continue;
                }
                int comment = trimmed.IndexOf('#');
                string id = (comment < 0 ? trimmed : trimmed[..comment]).Trim();
                failures[id] = comment < 0 ? "" : trimmed[(comment + 1)..].Trim();
            }
        }
        return failures;
    }

    internal static string Describe(Exception error)
    {
        Exception cause = Unwrap(error);
        string message = cause is ScenarioFailure ? cause.Message : cause.GetType().Name + ": " + cause.Message;
        return Regex.Replace(message, "\\s+", " ");
    }

    internal static Exception Unwrap(Exception error)
    {
        Exception current = error;
        while (current is TargetInvocationException { InnerException: { } inner })
        {
            current = inner;
        }
        return current;
    }
}

/// <summary>A scenario expectation that did not hold.</summary>
internal sealed class ScenarioFailure(string message) : Exception(message);

/// <summary>One received change notification, kept raw until a scenario compares it.</summary>
/// <remarks><c>Keys</c> holds the keys of a map event, one per element.</remarks>
internal sealed record Event(int Step, object? Source, string Property, string Kind, object? OldValue,
    object? NewValue, List<object?> Elements, List<int> Indices, List<object?>? Keys = null);

/// <summary>JSON helpers that follow Jackson's <c>asText</c> conventions used by the Java runner.</summary>
internal static class Json
{
    internal static string Text(JsonNode? node) => node switch
    {
        null => "",
        JsonValue value when value.GetValueKind() == JsonValueKind.String => value.GetValue<string>(),
        _ => node.ToJsonString(),
    };

    internal static bool Bool(JsonNode? node) =>
        node is JsonValue value && value.GetValueKind() == JsonValueKind.True;

    internal static int Int(JsonNode? node) =>
        node is JsonValue value && value.TryGetValue(out long whole) ? (int)whole
            : node is JsonValue real ? (int)real.GetValue<double>() : 0;

    internal static string Show(JsonNode? node) => node?.ToJsonString() ?? "null";
}

/// <summary>Executes the steps of one scenario against the generated C# model of one namespace.</summary>
internal sealed class Execution(string model)
{
    private static readonly string[] Operations =
    [
        "new", "set", "add", "insert", "remove", "clear", "check", "let", "equal", "notEqual", "nativeEqual",
        "nativeNotEqual", "same", "notSame", "copy", "readOnly", "instanceOf", "notInstanceOf", "listen", "unlisten",
        "events", "record", "recorded", "group", "nativeGroup", "nativeReplay", "manage", "undoAll", "redoAll", "properties", "methods", "annotations", "vmfAnnotation", "write", "read", "calls",
        "document", "validate", "put", "putAll", "removeKey", "find", "call", "replaceBehavior",
        "traverse", "visit", "openCursor", "cursorNext", "cursorReplace", "cursorInsert", "cursorRejectReadOnly",
        "writeProto", "readProto", "protoBytes",
    ];

    private static readonly Dictionary<string, ModelReflectionRegistry> Registries = new(StringComparer.Ordinal);

    private readonly Assembly assembly = typeof(Execution).Assembly;
    private readonly List<string> labelOrder = [];
    private readonly Dictionary<object, ModelTransaction> saved = new(ReferenceEqualityComparer.Instance);
    private readonly Dictionary<object, UndoHistory> histories = new(ReferenceEqualityComparer.Instance);
    private readonly Dictionary<string, object?> labels = new(StringComparer.Ordinal);
    private readonly Dictionary<string, List<Event>> events = new(StringComparer.Ordinal);
    private readonly Dictionary<string, IDisposable> subscriptions = new(StringComparer.Ordinal);
    private readonly Dictionary<string, List<ModelChange>> undone = new(StringComparer.Ordinal);
    private readonly Dictionary<string, string> documents = new(StringComparer.Ordinal);
    private readonly Dictionary<string, byte[]> messages = new(StringComparer.Ordinal);
    private SnapshotRegistry Snapshots => (SnapshotRegistry)ModelType("ModelSnapshot").GetProperty("Registry")!.GetValue(null)!;
    internal IReadOnlyDictionary<string, string> Documents => documents;
    private readonly Dictionary<string, ModelGraphCursor> cursors = new(StringComparer.Ordinal);
    private int step;

    private string Namespace => PortableRunner.BaseNamespace + char.ToUpperInvariant(model[0]) + model[1..];

    internal void Run(JsonArray steps)
    {
        foreach (var item in steps)
        {
            step++;
            var node = item!.AsObject();
            string operation = Operation(node);
            try
            {
                if (Json.Bool(node["fails"]))
                {
                    ExpectRejection(operation, node);
                }
                else
                {
                    Execute(operation, node);
                }
            }
            catch (ScenarioFailure failure)
            {
                throw new ScenarioFailure("step " + step + " (" + operation + "): " + failure.Message);
            }
            catch (Exception error)
            {
                throw new ScenarioFailure("step " + step + " (" + operation + ") threw " + PortableRunner.Describe(error));
            }
        }
    }

    private static string Operation(JsonObject node)
    {
        foreach (var (name, _) in node)
        {
            if (Operations.Contains(name))
            {
                return name;
            }
        }
        throw new ScenarioFailure("unknown step " + node.ToJsonString());
    }

    private void ExpectRejection(string operation, JsonObject node)
    {
        string before = Fingerprint();
        try
        {
            Execute(operation, node);
        }
        catch (ScenarioFailure)
        {
            throw;
        }
        catch (Exception)
        {
            string after = Fingerprint();
            if (before != after)
            {
                throw new ScenarioFailure("the rejected edit changed the model:\n before " + before + "\n after  " + after);
            }
            return;
        }
        throw new ScenarioFailure("expected the edit to be rejected, but it succeeded");
    }

    private void Execute(string operation, JsonObject node)
    {
        switch (operation)
        {
            case "new":
                Put(Json.Text(node["new"]), Json.Bool(node["reflect"]) || node.ContainsKey("typeOf")
                    ? CreateReflected(node) : Create(Json.Text(node["type"]), node["with"]));
                break;
            case "set":
                Set(Json.Text(node["set"]), node);
                break;
            case "add":
                Add(Json.Text(node["add"]), node, -1);
                break;
            case "insert":
                Add(Json.Text(node["insert"]), node, Json.Int(node["at"]));
                break;
            case "remove":
                Remove(Json.Text(node["remove"]), node);
                break;
            case "clear":
                ModelLists.Clear(MutableList(Json.Text(node["clear"])));
                break;
            case "put":
            {
                object map = MutableList(Json.Text(node["put"]));
                var (key, value) = MapTypes(map);
                ModelLists.Invoke(map, "Put", 2, ToClr(node["key"], key), ToClr(node["value"], value));
                break;
            }
            case "putAll":
            {
                object map = MutableList(Json.Text(node["putAll"]));
                ModelLists.Invoke(map, "PutAll", 1, Entries(node["entries"]!.AsArray(), MapTypes(map)));
                break;
            }
            case "removeKey":
            {
                object map = MutableList(Json.Text(node["removeKey"]));
                ModelLists.Invoke(map, "Remove", 1, ToClr(node["key"], MapTypes(map).Key));
                break;
            }
            case "find":
                Find(Json.Text(node["find"]), node);
                break;
            case "check":
                Check(Json.Text(node["check"]), node);
                break;
            case "let":
                Put(Json.Text(node["let"]), Resolve(Json.Text(node["path"])));
                break;
            case "equal":
                Pairs(node["equal"]!.AsArray(), (a, b) =>
                {
                    var registry = Registry(a);
                    if (!registry.ContentEquals(a, b) || !registry.ContentEquals(b, a))
                    {
                        throw new ScenarioFailure("expected content equality");
                    }
                    if (registry.ContentHashCode(a!) != Registry(b).ContentHashCode(b!))
                    {
                        throw new ScenarioFailure("content-equal objects have different content hash codes");
                    }
                });
                break;
            case "notEqual":
                Pairs(node["notEqual"]!.AsArray(), (a, b) =>
                {
                    var registry = Registry(a);
                    if (registry.ContentEquals(a, b) || registry.ContentEquals(b, a))
                    {
                        throw new ScenarioFailure("expected content inequality");
                    }
                });
                break;
            case "nativeEqual":
                Pairs(node["nativeEqual"]!.AsArray(), (a, b) =>
                {
                    if (!a!.Equals(b) || !b!.Equals(a) || a.GetHashCode() != b.GetHashCode())
                    {
                        throw new ScenarioFailure("expected native equality with equal hash codes");
                    }
                });
                break;
            case "nativeNotEqual":
                Pairs(node["nativeNotEqual"]!.AsArray(), (a, b) =>
                {
                    if (a!.Equals(b) || b!.Equals(a))
                    {
                        throw new ScenarioFailure("expected native inequality");
                    }
                });
                break;
            case "same":
                Pairs(node["same"]!.AsArray(), (a, b) =>
                {
                    if (!ReferenceEquals(a, b)) throw new ScenarioFailure("expected the same object");
                });
                break;
            case "notSame":
                Pairs(node["notSame"]!.AsArray(), (a, b) =>
                {
                    if (ReferenceEquals(a, b)) throw new ScenarioFailure("expected different objects");
                });
                break;
            case "copy":
            {
                object? source = Resolve(Json.Text(node["copy"]));
                Put(Json.Text(node["as"]), Registry(source).DeepCopy(source!));
                break;
            }
            case "readOnly":
            {
                object source = Resolve(Json.Text(node["readOnly"]))
                    ?? throw new NullReferenceException("cannot create a read-only view of null");
                MethodInfo asReadOnly = source.GetType().GetMethod("AsReadOnly", Type.EmptyTypes)
                    ?? throw new MissingMethodException(source.GetType().Name, "AsReadOnly");
                Put(Json.Text(node["as"]), asReadOnly.Invoke(source, null));
                break;
            }
            case "instanceOf":
            case "notInstanceOf":
            {
                string label = Json.Text(node[operation]);
                string type = Json.Text(node["type"]);
                bool instance = IsInstance(type, Resolve(label));
                if (instance != (operation == "instanceOf"))
                {
                    throw new ScenarioFailure("expected " + label + (instance ? " not " : " ") + "to be a " + type);
                }
                break;
            }
            case "listen":
                Listen(Json.Text(node["listen"]), Json.Text(node["as"]),
                    node.ContainsKey("scope") ? Json.Text(node["scope"]) : "recursive", node);
                break;
            case "calls":
                CheckCalls(Json.Text(node["calls"]), node["are"]!.AsArray());
                break;
            case "unlisten":
            {
                string name = Json.Text(node["unlisten"]);
                if (!subscriptions.Remove(name, out var subscription))
                {
                    throw new KeyNotFoundException("no listener '" + name + "'");
                }
                subscription.Dispose();
                break;
            }
            case "events":
                CheckEvents(Json.Text(node["events"]), node);
                break;
            case "group":
            case "nativeGroup":
            case "nativeReplay":
            case "manage":
            {
                var root = Resolve(Json.Text(node[operation]))!;
                var stream = ModelChanges.For(root);
                if (operation == "group")
                {
                    stream.Edit(() => Run(node["steps"]!.AsArray()));
                    break;
                }
                if (operation == "nativeGroup")
                {
                    var tx = ChangeRecorder.Capture(root, () => Run(node["steps"]!.AsArray()));
                    if (tx.Changes.Count == 0) throw new ScenarioFailure("expected a nonempty transaction");
                    saved[root] = tx;
                    break;
                }
                string action = Json.Text(node["action"]);
                bool undo = action == "undo";
                string result;
                bool available;
                if (operation == "nativeReplay")
                {
                    var transaction = saved[root];
                    available = undo ? transaction.CanUndo : transaction.CanRedo;
                    result = (undo ? transaction.Undo() : transaction.Redo()) ? "applied" : "stale";
                }
                else
                {
                    if (action == "open")
                    {
                        histories[root] = UndoHistory.Open(root, node["limit"]?.GetValue<int>() ?? int.MaxValue);
                        break;
                    }
                    var history = histories[root];
                    if (action == "clear") { history.Clear(); break; }
                    if (action == "close") { history.Dispose(); break; }
                    available = undo ? history.CanUndo : history.CanRedo;
                    result = (undo ? history.Undo() : history.Redo()).ToString().ToLowerInvariant();
                }
                if (result != Json.Text(node["expect"]) || available != (result == "applied"))
                    throw new ScenarioFailure($"{action} returned {result}, available={available}");
                break;
            }
            case "record":
                Changes(Resolve(Json.Text(node["record"]))).Start();
                break;
            case "recorded":
            {
                int count = Changes(Resolve(Json.Text(node["recorded"]))).HistoryCount;
                int wanted = Json.Int(node["count"]);
                if (count != wanted)
                {
                    throw new ScenarioFailure("expected " + wanted + " recorded changes, found " + count);
                }
                break;
            }
            case "undoAll":
                UndoAll(Json.Text(node["undoAll"]));
                break;
            case "redoAll":
            {
                string label = Json.Text(node["redoAll"]);
                if (!undone.Remove(label, out var changes))
                {
                    throw new KeyNotFoundException("nothing undone for '" + label + "'");
                }
                foreach (var change in changes)
                {
                    change.Redo();
                }
                break;
            }
            case "properties":
            {
                var names = Reflect(Resolve(Json.Text(node["properties"]))).Properties.Select(p => p.Name).ToList();
                var expected = node["are"]!.AsArray().Select(name => Json.Text(name)).ToList();
                if (!names.SequenceEqual(expected))
                {
                    throw new ScenarioFailure("expected properties " + List(expected) + ", found " + List(names));
                }
                break;
            }
            case "annotations":
                CheckAnnotations(Json.Text(node["annotations"]), node["are"]!.AsArray());
                break;
            case "vmfAnnotation":
                CheckVmfAnnotation(Json.Text(node["vmfAnnotation"]), Json.Text(node["key"]), node);
                break;
            case "writeProto":
            {
                var mode = Enum.Parse<ReferenceMode>(node["references"]?.GetValue<string>() ?? "ids", true);
                var root = Resolve(Json.Text(node["writeProto"])) ?? throw new ScenarioFailure("cannot write null");
                string label = Json.Text(node["as"]);
                messages[label] = SnapshotProtobuf.Write(root, Snapshots, mode);
                documents[label] = Convert.ToHexStringLower(messages[label]);
                break;
            }
            case "protoBytes":
            {
                string actual = Convert.ToHexStringLower(messages[Json.Text(node["protoBytes"])]);
                if (actual != Json.Text(node["hex"])) throw new ScenarioFailure($"different Protobuf bytes {actual}");
                break;
            }
            case "readProto":
            {
                string source = Json.Text(node["readProto"]);
                var bytes = messages.GetValueOrDefault(source) ?? Convert.FromHexString(source);
                var mode = Enum.Parse<ReferenceMode>(node["references"]?.GetValue<string>() ?? "ids", true);
                var value = SnapshotProtobuf.Read(bytes, ModelType(Json.Text(node["type"])), Snapshots, mode);
                Put(node["as"]?.GetValue<string>() ?? "", value);
                break;
            }
            case "write":
            {
                object root = Resolve(Json.Text(node["write"])) ?? throw new ScenarioFailure("cannot write null");
                bool plain = node["plain"] is JsonNode flag && flag.GetValue<bool>();
                bool omit = node["references"] is JsonNode mode && mode.GetValue<string>() == "omit";
                documents[Json.Text(node["as"])] = (string)(plain
                    ? omit
                        ? Invoke(SnapshotMethod("WritePlain", 2).MakeGenericMethod(root.GetType()), root, ReferenceMode.Omit)
                        : Invoke(SnapshotMethod("WritePlain", 1).MakeGenericMethod(root.GetType()), root)
                    : Invoke(SnapshotMethod("Write", 1), root))!;
                break;
            }
            case "read":
            {
                Type type = ModelType(Json.Text(node["type"]));
                bool plain = node["plain"] is JsonNode flag && flag.GetValue<bool>();
                MethodInfo read = SnapshotMethod(plain ? "ReadPlain" : "Read", 1).MakeGenericMethod(type);
                Put(Json.Text(node["as"]), Invoke(read, Document(node["read"])));
                break;
            }
            case "document":
            {
                string name = Json.Text(node["document"]);
                JsonNode? actual = JsonNode.Parse(Document(node["document"]));
                if (!SameJson(actual, node["is"]))
                {
                    throw new ScenarioFailure(name + ": expected " + Json.Show(node["is"]) + ", written "
                        + Json.Show(actual));
                }
                break;
            }
            case "validate":
                CheckIssues(Json.Text(node["validate"]), node["issues"]!.AsArray());
                break;
            case "methods":
            {
                var methods = Catalog.TypeOf(Resolve(Json.Text(node["methods"]))!)!.Methods;
                var actual = methods.Select(m => m.Name).OrderBy(n => n, StringComparer.Ordinal).ToList();
                if (!actual.SequenceEqual(node["are"]!.AsArray().Select(n => Json.Text(n))))
                    throw new ScenarioFailure("found methods " + List(actual));
                break;
            }
            case "call":
                Call(Json.Text(node["call"]), node);
                break;
            case "replaceBehavior":
                ReplaceBehavior(Json.Text(node["replaceBehavior"]), Json.Text(node["with"]));
                break;
            case "traverse":
                CheckTraverse(node);
                break;
            case "visit":
                CheckVisit(node);
                break;
            case "openCursor":
            {
                object root = Resolve(Json.Text(node["openCursor"]))
                    ?? throw new ArgumentNullException("root");
                ModelTraversalStrategy strategy = TraversalStrategy(node["strategy"] is null ? "uniqueNode" : Json.Text(node["strategy"]));
                var registry = Registry(root);
                cursors[Json.Text(node["as"])] = strategy == ModelTraversalStrategy.ContainmentTree
                    ? registry.OpenContainmentCursor(root)
                    : registry.OpenGraphCursor(root, strategy);
                break;
            }
            case "cursorNext":
                CursorNext(node);
                break;
            case "cursorReplace":
            {
                var cursor = Cursor(Json.Text(node["cursorReplace"]));
                object? replacement = node["obj"] is null ? null : Resolve(Json.Text(node["obj"]));
                cursor.ReplaceCurrent(replacement);
                break;
            }
            case "cursorInsert":
            {
                var cursor = Cursor(Json.Text(node["cursorInsert"]));
                object? inserted = node["obj"] is null ? null : Resolve(Json.Text(node["obj"]));
                cursor.InsertAfterCurrent(inserted);
                break;
            }
            case "cursorRejectReadOnly":
            {
                object root = Resolve(Json.Text(node["cursorRejectReadOnly"]))
                    ?? throw new ArgumentNullException("root");
                ModelTraversalStrategy strategy = TraversalStrategy(node["strategy"] is null ? "containmentTree" : Json.Text(node["strategy"]));
                var registry = Registry(root);
                using var cursor = strategy == ModelTraversalStrategy.ContainmentTree
                    ? registry.OpenContainmentCursor(root)
                    : registry.OpenGraphCursor(root, strategy);
                int advance = node["advance"] is null ? 1 : Json.Int(node["advance"]);
                for (int i = 0; i < advance; i++)
                {
                    if (!cursor.MoveNext())
                    {
                        throw new ScenarioFailure("cursor ended before step " + (i + 1));
                    }
                }
                object? replacement = node["obj"] is null ? null : Resolve(Json.Text(node["obj"]));
                cursor.ReplaceCurrent(replacement);
                break;
            }
            default:
                throw new ScenarioFailure("unsupported operation " + operation);
        }
    }

    private static ModelTraversalStrategy TraversalStrategy(string name) => name switch
    {
        "containmentTree" => ModelTraversalStrategy.ContainmentTree,
        "uniqueNode" => ModelTraversalStrategy.UniqueNode,
        "uniqueProperty" => ModelTraversalStrategy.UniqueProperty,
        _ => throw new ScenarioFailure("unknown traversal strategy '" + name + "'"),
    };

    private ModelGraphCursor Cursor(string name) =>
        cursors.TryGetValue(name, out var cursor) ? cursor : throw new ScenarioFailure("unknown cursor '" + name + "'");

    private void CheckTraverse(JsonObject node)
    {
        object root = Resolve(Json.Text(node["traverse"])) ?? throw new ScenarioFailure("cannot traverse null");
        var strategy = TraversalStrategy(node["strategy"] is null ? "uniqueNode" : Json.Text(node["strategy"]));
        bool requireReadOnly = Json.Bool(node["readOnly"]);
        var actual = Registry(root).Traverse(root, strategy).ToList();
        var expected = node["objs"]!.AsArray().Select(item => Resolve(Json.Text(item))).ToList();
        if (actual.Count != expected.Count)
        {
            throw new ScenarioFailure("expected " + expected.Count + " traversed objects, found " + actual.Count);
        }
        for (int i = 0; i < expected.Count; i++)
        {
            object found = actual[i];
            if (requireReadOnly && !Reflect(found).IsReadOnly)
            {
                throw new ScenarioFailure("traversed object at index " + i + " is not read-only");
            }
            if (!ReferenceEquals(found, expected[i]))
            {
                throw new ScenarioFailure("traversed object mismatch at index " + i);
            }
        }
    }

    private void CheckVisit(JsonObject node)
    {
        object root = Resolve(Json.Text(node["visit"])) ?? throw new ScenarioFailure("cannot visit null");
        var strategy = TraversalStrategy(node["strategy"] is null ? "uniqueNode" : Json.Text(node["strategy"]));
        var actual = new List<(string Kind, object Node)>();
        Registry(root).Visit(root, item => actual.Add(("enter", item)), item => actual.Add(("exit", item)), strategy);
        var expected = node["trace"]!.AsArray();
        if (actual.Count != expected.Count)
        {
            throw new ScenarioFailure("expected " + expected.Count + " visit callbacks, found " + actual.Count);
        }
        for (int i = 0; i < expected.Count; i++)
        {
            string entry = Json.Text(expected[i]);
            int colon = entry.IndexOf(':');
            string kind = entry[..colon];
            object? wanted = Resolve(entry[(colon + 1)..]);
            if (actual[i].Kind != kind || !ReferenceEquals(actual[i].Node, wanted))
            {
                throw new ScenarioFailure("visit trace mismatch at " + i + ": expected " + entry + ", got " + actual[i].Kind);
            }
        }
    }

    private void CursorNext(JsonObject node)
    {
        var cursor = Cursor(Json.Text(node["cursorNext"]));
        if (Json.Bool(node["done"]))
        {
            if (cursor.MoveNext())
            {
                throw new ScenarioFailure("expected cursor to be exhausted, but it had another element");
            }
            return;
        }
        if (!cursor.MoveNext())
        {
            throw new ScenarioFailure("expected cursor to yield an element, but it was exhausted");
        }
        object? expected = Resolve(Json.Text(node["obj"]));
        if (!ReferenceEquals(cursor.Current, expected))
        {
            throw new ScenarioFailure("cursor yielded unexpected object");
        }
        if (node.ContainsKey("canInsertAfter"))
        {
            bool expectedInsert = Json.Bool(node["canInsertAfter"]);
            if (cursor.CanInsertAfter != expectedInsert)
            {
                throw new ScenarioFailure("expected canInsertAfter=" + expectedInsert + ", got " + cursor.CanInsertAfter);
            }
        }
    }

    /// <summary>A local document, a peer's original JSON text, or a literal JSON value.</summary>
    private string Document(JsonNode? source)
    {
        if (source is JsonValue)
        {
            string name = Json.Text(source);
            return documents.TryGetValue(name, out var text) ? text
                : throw new ScenarioFailure("unknown document '" + name + "'");
        }
        return source?["text"]?.GetValue<string>() ?? source?["json"]?.ToJsonString() ?? throw new ScenarioFailure("missing document");
    }

    private MethodInfo SnapshotMethod(string name, int parameters)
    {
        Type snapshot = assembly.GetType(Namespace + ".ModelSnapshot")
            ?? throw new ScenarioFailure("no ModelSnapshot in " + Namespace);
        return snapshot.GetMethods(BindingFlags.Public | BindingFlags.Static)
            .First(method => method.Name == name && method.GetParameters().Length == parameters);
    }

    private static object? Invoke(MethodInfo method, params object?[] arguments)
    {
        try
        {
            return method.Invoke(null, arguments);
        }
        catch (TargetInvocationException error) when (error.InnerException is not null)
        {
            System.Runtime.ExceptionServices.ExceptionDispatchInfo.Capture(error.InnerException).Throw();
            throw;
        }
    }

    /// <summary>JSON equality: objects ignore key order, numbers compare by value.</summary>
    private static bool SameJson(JsonNode? actual, JsonNode? expected)
    {
        if (expected is null || actual is null) return expected is null && actual is null;
        if (expected is JsonObject expectedObject)
        {
            return actual is JsonObject actualObject && actualObject.Count == expectedObject.Count
                && expectedObject.All(field => actualObject.TryGetPropertyValue(field.Key, out var value)
                    && SameJson(value, field.Value));
        }
        if (expected is JsonArray expectedArray)
        {
            return actual is JsonArray actualArray && actualArray.Count == expectedArray.Count
                && expectedArray.Select((item, index) => SameJson(actualArray[index], item)).All(same => same);
        }
        var left = expected.AsValue();
        var right = actual as JsonValue;
        if (right is null) return false;
        if (left.GetValueKind() == JsonValueKind.Number || right.GetValueKind() == JsonValueKind.Number)
        {
            return left.GetValueKind() == right.GetValueKind()
                && decimal.Parse(left.ToJsonString(), NumberStyles.Float, CultureInfo.InvariantCulture)
                    == decimal.Parse(right.ToJsonString(), NumberStyles.Float, CultureInfo.InvariantCulture);
        }
        return left.ToJsonString() == right.ToJsonString();
    }

    private void Put(string label, object? value)
    {
        if (!labels.ContainsKey(label))
        {
            labelOrder.Add(label);
        }
        labels[label] = value;
    }

    // ---------------------------------------------------------------------------------------- object access

    /// <summary>A generated type by its model name; a generic model type is found as its generic definition.</summary>
    private Type? FindModelType(string name) => assembly.GetType(Namespace + "." + name)
        ?? assembly.GetTypes().FirstOrDefault(type => type.Namespace == Namespace && type.IsGenericTypeDefinition
            && type.DeclaringType is null && type.Name.StartsWith(name + "`", StringComparison.Ordinal));

    /// <summary>An instance check that also accepts every construction of a generic type definition.</summary>
    private static bool IsInstanceOf(Type type, object value)
    {
        if (!type.IsGenericTypeDefinition)
        {
            return type.IsInstanceOfType(value);
        }
        for (Type? current = value.GetType(); current is not null; current = current.BaseType)
        {
            if (current.IsGenericType && current.GetGenericTypeDefinition() == type)
            {
                return true;
            }
        }
        return value.GetType().GetInterfaces()
            .Any(contract => contract.IsGenericType && contract.GetGenericTypeDefinition() == type);
    }

    private Type ModelType(string name) => FindModelType(name)
        ?? throw new TypeLoadException("no generated type " + Namespace + "." + name);

    /// <summary>
    /// C# maps an interface-only VMF type to an abstract class, plus an <c>I</c>-prefixed interface when a type has
    /// several model supertypes; an immutable type implements its supertypes' read-only interfaces instead.
    /// </summary>
    private bool IsInstance(string name, object? value)
    {
        Type? direct = FindModelType(name);
        Type? contract = FindModelType("I" + name);
        if (direct is null && contract is null)
        {
            throw new TypeLoadException("no generated type " + Namespace + "." + name);
        }
        if (value is null)
        {
            return false;
        }
        if (direct is not null && IsInstanceOf(direct, value) || contract is not null && IsInstanceOf(contract, value))
        {
            return true;
        }
        Type? view = FindModelType("IReadOnly" + name);
        return value is IImmutableModel && view is not null && IsInstanceOf(view, value);
    }

    private ModelTypeCatalog Catalog => (ModelTypeCatalog)ModelType("ModelSnapshot").GetProperty("TypeCatalog")!.GetValue(null)!;

    private object CreateReflected(JsonObject node)
    {
        var catalog = Catalog;
        var type = (node.ContainsKey("typeOf") ? catalog.TypeOf(Object(node["typeOf"])!)
            : catalog.Find(ModelType(Json.Text(node["type"]))))
            ?? throw new ScenarioFailure("Missing reflected type");
        if (node["with"] is not JsonObject fields) return type.NewInstance();
        var builder = type.NewBuilder();
        foreach (var (name, value) in fields) builder.With(name, ToClr(value, typeof(object)));
        return builder.Build();
    }

    private object Create(string type, JsonNode? with)
    {
        Type modelType = ModelType(type);
        if (with is null)
        {
            if (modelType.IsAbstract || modelType.IsInterface)
            {
                // Like `new Named()`, which the C# compiler rejects for an interface-only type.
                return Activator.CreateInstance(modelType)!;
            }
            if (modelType.GetConstructor(Type.EmptyTypes) is { } constructor)
            {
                return constructor.Invoke(null);
            }
            // Immutable types are created by their builders only.
        }
        MethodInfo newBuilder = modelType.GetMethod("NewBuilder", BindingFlags.Public | BindingFlags.Static, Type.EmptyTypes)
            ?? throw new MissingMethodException(modelType.Name, "NewBuilder");
        object builder = newBuilder.Invoke(null, null)!;
        Type builderType = newBuilder.ReturnType;
        if (with is JsonObject fields)
        {
            foreach (var (property, value) in fields)
            {
                ApplyBuilderValue(builder, builderType, property, value);
            }
        }
        MethodInfo build = builderType.GetMethod("Build", Type.EmptyTypes)
            ?? throw new MissingMethodException(builderType.Name, "Build");
        return build.Invoke(builder, null)!;
    }

    private void ApplyBuilderValue(object builder, Type builderType, string property, JsonNode? value)
    {
        string name = "With" + char.ToUpperInvariant(property[0]) + property[1..];
        var attempts = new List<string>();
        foreach (MethodInfo method in builderType.GetMethods(BindingFlags.Public | BindingFlags.Instance))
        {
            if (!string.Equals(method.Name, name, StringComparison.OrdinalIgnoreCase) || method.GetParameters().Length != 1)
            {
                continue;
            }
            Type parameter = method.GetParameters()[0].ParameterType;
            object? argument;
            try
            {
                if (value is JsonArray array && parameter.IsArray)
                {
                    Type element = parameter.GetElementType()!;
                    var items = Array.CreateInstance(element, array.Count);
                    for (int i = 0; i < array.Count; i++)
                    {
                        items.SetValue(Fit(element, ToClr(array[i], element)), i);
                    }
                    argument = items;
                }
                else if (value is JsonObject map && map.ContainsKey("entries") && ElementOf(parameter) is { } pair
                    && pair.IsGenericType && pair.GetGenericTypeDefinition() == typeof(KeyValuePair<,>))
                {
                    var types = pair.GetGenericArguments();
                    argument = Entries(map["entries"]!.AsArray(), (types[0], types[1]));
                }
                else if (value is JsonArray list && ElementOf(parameter) is { } element)
                {
                    var items = (IList)Activator.CreateInstance(typeof(List<>).MakeGenericType(element))!;
                    foreach (var item in list)
                    {
                        items.Add(Fit(element, ToClr(item, element)));
                    }
                    argument = items;
                }
                else if (value is not JsonArray && !parameter.IsArray && ElementOf(parameter) is null)
                {
                    argument = Fit(parameter, ToClr(value, parameter));
                }
                else
                {
                    continue;
                }
            }
            catch (ArgumentException)
            {
                attempts.Add(parameter.Name);
                continue;
            }
            method.Invoke(builder, [argument]);
            return;
        }
        throw new ScenarioFailure("no builder method " + name + " accepts " + Json.Show(value)
            + " (tried " + List(attempts) + ")");
    }

    /// <summary>Returns the value if it is assignable to the parameter type; otherwise signals a mismatch.</summary>
    private static object? Fit(Type type, object? value)
    {
        if (value is null || type.IsInstanceOfType(value)
            || Nullable.GetUnderlyingType(type)?.IsInstanceOfType(value) == true)
        {
            return value;
        }
        throw new ArgumentException("type");
    }

    /// <summary>The element type of a sequence parameter, or null for scalars, strings and model objects.</summary>
    private static Type? ElementOf(Type type)
    {
        if (type == typeof(string))
        {
            return null;
        }
        if (type.IsGenericType && type.GetGenericTypeDefinition() == typeof(IEnumerable<>))
        {
            return type.GetGenericArguments()[0];
        }
        return type.GetInterfaces()
            .FirstOrDefault(i => i.IsGenericType && i.GetGenericTypeDefinition() == typeof(IEnumerable<>))
            ?.GetGenericArguments()[0];
    }

    internal object? Resolve(string path)
    {
        var segments = Parse(path);
        if (!labels.TryGetValue(segments[0].Name, out object? current))
        {
            throw new ScenarioFailure("unknown label '" + segments[0].Name + "'");
        }
        current = Index(current, segments[0].Index, path);
        foreach (var segment in segments.Skip(1))
        {
            if (current is null)
            {
                throw new ScenarioFailure("null before '" + segment.Name + "' in " + path);
            }
            current = Index(Property(current, segment.Name).Get(), segment.Index, path);
        }
        return current;
    }

    private static object? Index(object? value, string? index, string path)
    {
        if (index is null)
        {
            return value;
        }
        if (value is not IEnumerable items || value is string)
        {
            throw new ScenarioFailure("cannot index " + path);
        }
        return items.Cast<object?>().ElementAt(int.Parse(index, CultureInfo.InvariantCulture));
    }

    /// <summary>Splits <c>a.b[2].c</c> into (name, index) pairs.</summary>
    private static List<(string Name, string? Index)> Parse(string path)
    {
        var segments = new List<(string, string?)>();
        foreach (string part in path.Split('.'))
        {
            int bracket = part.IndexOf('[');
            segments.Add(bracket < 0 ? (part, null) : (part[..bracket], part[(bracket + 1)..^1]));
        }
        return segments;
    }

    /// <summary>Resolves everything but the last segment and returns (owner, last name, last index).</summary>
    private (object? Owner, string Name, string? Index) Owner(string path)
    {
        int dot = path.LastIndexOf('.');
        if (dot < 0)
        {
            throw new ScenarioFailure("expected owner.property in " + path);
        }
        var last = Parse(path[(dot + 1)..])[0];
        return (Resolve(path[..dot]), last.Name, last.Index);
    }

    private ModelProperty Property(object? owner, string name) =>
        Reflect(owner).FindProperty(name)
        ?? throw new ScenarioFailure(owner!.GetType().Name + " has no property '" + name + "'");

    private ModelReflection Reflect(object? value) => Registry(value).Reflect(value!);

    private static bool IsModelObject(object? value) =>
        value is not null and not string && value.GetType().Namespace is { } ns
        && ns.StartsWith(PortableRunner.BaseNamespace, StringComparison.Ordinal);

    /// <summary>The reflection registry generated for the namespace of a model object or read-only view.</summary>
    private static ModelReflectionRegistry Registry(object? value)
    {
        if (!IsModelObject(value))
        {
            throw new ScenarioFailure("not a model object: " + (value ?? "null"));
        }
        string ns = value!.GetType().Namespace!;
        lock (Registries)
        {
            if (!Registries.TryGetValue(ns, out var registry))
            {
                Type snapshot = value.GetType().Assembly.GetType(ns + ".ModelSnapshot")
                    ?? throw new TypeLoadException("no ModelSnapshot in " + ns);
                registry = (ModelReflectionRegistry)snapshot.GetProperty("Reflection")!.GetValue(null)!;
                Registries[ns] = registry;
            }
            return registry;
        }
    }

    /// <summary>The change stream of a model object, or of a read-only view's own projected stream.</summary>
    private static ChangeStream Changes(object? value)
    {
        if (!IsModelObject(value))
        {
            throw new ScenarioFailure("not a model object: " + (value ?? "null"));
        }
        // Mutable models may also implement their supertypes' read-only interfaces; only views and immutable
        // objects use the projected read-only stream.
        return value is not IModelReadOnlyProjection && value is IReadOnlyModelView view
            ? new ChangeStream(null, view.VmfChanges)
            : new ChangeStream(ModelChanges.For(value!), null);
    }

    private sealed class ChangeStream(ModelChanges? mutable, ReadOnlyModelChanges? view)
    {
        internal ModelChanges Mutable => mutable
            ?? throw new InvalidOperationException("a read-only view has no undoable history");

        internal int HistoryCount => mutable?.History.Count ?? view!.History.Count;

        internal void Start()
        {
            if (mutable is not null) mutable.Start();
            else view!.Start();
        }

        internal IDisposable Listen(Func<ModelChange, List<Event>> local, Func<ReadOnlyModelChange, List<Event>> projected,
            Action<List<Event>> receive, ModelChangeScope scope) => mutable is not null
            ? mutable.AddListener(change => receive(local(change)), scope)
            : view!.AddListener(change => receive(projected(change)), scope);
    }

    /// <summary>The key and value types of a scalar map or its read-only view.</summary>
    private static (Type Key, Type Value) MapTypes(object map)
    {
        Type dictionary = map.GetType().GetInterfaces().Append(map.GetType())
            .FirstOrDefault(type => type.IsGenericType && type.GetGenericTypeDefinition() == typeof(IReadOnlyDictionary<,>))
            ?? throw new ScenarioFailure(map.GetType().Name + " is not a map");
        var arguments = dictionary.GetGenericArguments();
        return (arguments[0], arguments[1]);
    }

    private static bool IsMap(object? value) => value is not null && value.GetType().GetInterfaces()
        .Any(type => type.IsGenericType && type.GetGenericTypeDefinition() == typeof(IReadOnlyDictionary<,>));

    /// <summary>Map entries written as <c>[[key, value], ...]</c>, as a list of key/value pairs.</summary>
    private IList Entries(JsonArray pairs, (Type Key, Type Value) types)
    {
        Type pair = typeof(KeyValuePair<,>).MakeGenericType(types.Key, types.Value);
        var entries = (IList)Activator.CreateInstance(typeof(List<>).MakeGenericType(pair))!;
        foreach (var item in pairs)
        {
            entries.Add(Activator.CreateInstance(pair, ToClr(item![0], types.Key), ToClr(item[1], types.Value)));
        }
        return entries;
    }

    private static (object? Key, object? Value) Entry(object? pair) =>
        (pair!.GetType().GetProperty("Key")!.GetValue(pair), pair.GetType().GetProperty("Value")!.GetValue(pair));

    /// <summary>Calls the generated lookup <c>Find&lt;Property&gt;By&lt;Key&gt;</c> of a keyed collection's owner.</summary>
    private void Find(string path, JsonObject node)
    {
        var (owner, name, _) = Owner(path);
        string lookup = "Find" + name + "By" + Json.Text(node["by"]);
        MethodInfo method = owner!.GetType().GetMethods(BindingFlags.Public | BindingFlags.Instance)
            .FirstOrDefault(candidate => string.Equals(candidate.Name, lookup, StringComparison.OrdinalIgnoreCase)
                && candidate.GetParameters().Length == 1)
            ?? throw new ScenarioFailure("no lookup " + lookup);
        object? found = InvokeOn(method, owner, ToClr(node["key"], method.GetParameters()[0].ParameterType));
        object? expected = Object(node["obj"]);
        if (!ReferenceEquals(found, expected))
        {
            throw new ScenarioFailure(lookup + "(" + Json.Show(node["key"]) + "): expected " + Render(expected)
                + ", found " + Render(found));
        }
    }

    private static object? InvokeOn(MethodInfo method, object target, params object?[] arguments)
    {
        try
        {
            return method.Invoke(target, arguments);
        }
        catch (TargetInvocationException error) when (error.InnerException is not null)
        {
            System.Runtime.ExceptionServices.ExceptionDispatchInfo.Capture(error.InnerException).Throw();
            throw;
        }
    }

    private object MutableList(string path)
    {
        object? value = Resolve(path);
        if (value is not IEnumerable || value is string)
        {
            throw new ScenarioFailure(path + " is not a list");
        }
        return value;
    }

    // ---------------------------------------------------------------------------------------- edits

    private void Set(string path, JsonObject node)
    {
        var (owner, name, index) = Owner(path);
        ModelProperty property = Property(owner, name);
        if (index is not null)
        {
            object list = property.Get() ?? throw new NullReferenceException(name + " is null");
            ModelLists.Set(list, int.Parse(index, CultureInfo.InvariantCulture), Single(node, property.ValueType));
            return;
        }
        property.Set(Single(node, property.ValueType));
    }

    private void Add(string path, JsonObject node, int index)
    {
        var (owner, name, _) = Owner(path);
        ModelProperty property = Property(owner, name);
        object list = property.Get() ?? throw new NullReferenceException(name + " is null");
        if (node.ContainsKey("objs") || node.ContainsKey("values"))
        {
            ModelLists.AddRange(list, index, Many(node, property.ValueType));
        }
        else if (index < 0)
        {
            ModelLists.Add(list, Single(node, property.ValueType));
        }
        else
        {
            ModelLists.Insert(list, index, Single(node, property.ValueType));
        }
    }

    private void Remove(string path, JsonObject node)
    {
        object list = MutableList(path);
        if (node.ContainsKey("at"))
        {
            ModelLists.RemoveAt(list, Json.Int(node["at"]));
            return;
        }
        bool identity = node.ContainsKey("obj");
        object? target = identity ? Object(node["obj"]) : null;
        int position = 0;
        foreach (object? element in (IEnumerable)list)
        {
            if (identity ? ReferenceEquals(element, target) : SameScalar(element, node["value"]))
            {
                if (ModelLists.IsOrdered(list))
                {
                    ModelLists.RemoveAt(list, position);
                }
                else
                {
                    // Sets have no positions; they remove the element itself.
                    ModelLists.Invoke(list, "Remove", 1, element);
                }
                return;
            }
            position++;
        }
        throw new ScenarioFailure("nothing to remove from " + path);
    }

    private object? Single(JsonObject node, Type type)
    {
        if (node.ContainsKey("obj"))
        {
            return Object(node["obj"]);
        }
        if (node.ContainsKey("value"))
        {
            return ToClr(node["value"], type);
        }
        throw new ScenarioFailure("missing 'obj' or 'value'");
    }

    private List<object?> Many(JsonObject node, Type type) => node.ContainsKey("objs")
        ? node["objs"]!.AsArray().Select(Object).ToList()
        : node["values"]!.AsArray().Select(value => ToClr(value, type)).ToList();

    private object? Object(JsonNode? label) => label is null ? null : Resolve(Json.Text(label));

    /// <summary>JSON forms of host values: external value types by their property names.</summary>
    private static readonly JsonSerializerOptions HostJson = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
    };

    /// <summary>Calls a delegated method; the last arguments fill a params array. Checks "result" or "resultObj".</summary>
    private void Call(string path, JsonObject node)
    {
        var (owner, name, _) = Owner(path);
        if (owner is null)
        {
            throw new ScenarioFailure("null before " + name + " in " + path);
        }
        var args = node["args"]?.AsArray() ?? new JsonArray();
        if (Json.Bool(node["reflect"]))
        {
            var type = Catalog.TypeOf(owner)!;
            var operation = node["arity"] is JsonNode arity
                ? type.Methods.Single(m => m.Name == name && m.ArgumentTypes.Count == arity.GetValue<int>())
                : type.FindMethod(name) ?? throw new ScenarioFailure("Missing method " + path);
            var values = args.Select((a, i) => a is JsonArray && i < operation.ArgumentTypes.Count
                ? a.Deserialize(operation.ArgumentTypes[i]) : ToClr(a, typeof(object))).ToArray();
            CheckCallResult(path, node, operation.InvokeArguments(owner, values));
            return;
        }
        string member = char.ToUpperInvariant(name[0]) + name[1..];
        MethodInfo method = owner.GetType().GetMethods(BindingFlags.Public | BindingFlags.Instance)
            .FirstOrDefault(candidate => candidate.Name == member && Accepts(candidate, args.Count))
            ?? throw new ScenarioFailure(path + " is not a method that takes " + args.Count + " arguments");
        var parameters = method.GetParameters();
        var arguments = new object?[parameters.Length];
        for (int i = 0; i < parameters.Length; i++)
        {
            if (IsParams(parameters[i]))
            {
                Type element = parameters[i].ParameterType.GetElementType()!;
                var rest = Array.CreateInstance(element, args.Count - i);
                for (int j = i; j < args.Count; j++)
                {
                    rest.SetValue(ToClr(args[j], element), j - i);
                }
                arguments[i] = rest;
            }
            else
            {
                arguments[i] = ToClr(args[i], parameters[i].ParameterType);
            }
        }
        object? result;
        try
        {
            result = method.Invoke(owner, arguments);
        }
        catch (TargetInvocationException error) when (error.InnerException is not null)
        {
            System.Runtime.ExceptionServices.ExceptionDispatchInfo.Capture(error.InnerException).Throw();
            throw;
        }
        CheckCallResult(path, node, result);
    }

    private void CheckCallResult(string path, JsonObject node, object? result)
    {
        if (node.ContainsKey("result") && !SameScalar(result, node["result"]))
        {
            throw new ScenarioFailure(path + ": expected " + Json.Show(node["result"]) + ", returned " + Render(result));
        }
        if (node.ContainsKey("resultObj") && !ReferenceEquals(result, Object(node["resultObj"])))
        {
            throw new ScenarioFailure(path + ": expected " + Json.Show(node["resultObj"]) + ", returned " + Render(result));
        }
    }

    private static bool IsParams(ParameterInfo parameter) => parameter.IsDefined(typeof(ParamArrayAttribute));

    private static bool Accepts(MethodInfo method, int count)
    {
        var parameters = method.GetParameters();
        return parameters.Length == count
            || parameters.Length > 0 && IsParams(parameters[^1]) && count >= parameters.Length - 1;
    }

    /// <summary>Replaces the behavior of one object with a new instance of a host class in Vmf.Portable.Hosts.</summary>
    private void ReplaceBehavior(string path, string name)
    {
        object target = Resolve(path) ?? throw new ScenarioFailure(path + " is null");
        Type type = typeof(Execution).Assembly.GetType("Vmf.Portable.Hosts." + name)
            ?? throw new ScenarioFailure("no host behavior Vmf.Portable.Hosts." + name);
        object behavior = Activator.CreateInstance(type)!;
        MethodInfo replace = target.GetType().GetMethods(BindingFlags.Public | BindingFlags.Instance)
            .FirstOrDefault(method => method.Name == "ReplaceBehavior" && method.GetParameters().Length == 1
                && method.GetParameters()[0].ParameterType.IsInstanceOfType(behavior))
            ?? throw new ScenarioFailure(name + " is not a behavior of " + target.GetType().Name);
        try
        {
            replace.Invoke(target, [behavior]);
        }
        catch (TargetInvocationException error) when (error.InnerException is not null)
        {
            System.Runtime.ExceptionServices.ExceptionDispatchInfo.Capture(error.InnerException).Throw();
            throw;
        }
    }

    /// <summary>An untyped Object value as C# reads it from a document: maps, lists, int, long, BigInteger, double.</summary>
    private static object? ToUntyped(JsonNode? value)
    {
        switch (value)
        {
            case null:
                return null;
            case JsonObject map:
                return map.ToDictionary(field => field.Key, field => ToUntyped(field.Value), StringComparer.Ordinal);
            case JsonArray list:
                return list.Select(ToUntyped).ToList();
        }
        var scalar = value.AsValue();
        switch (scalar.GetValueKind())
        {
            case JsonValueKind.True:
                return true;
            case JsonValueKind.False:
                return false;
            case JsonValueKind.String:
                return scalar.GetValue<string>();
            case JsonValueKind.Number:
                string text = scalar.ToJsonString();
                if (text.AsSpan().IndexOfAny('.', 'E', 'e') >= 0) return double.Parse(text, CultureInfo.InvariantCulture);
                if (int.TryParse(text, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out int small)) return small;
                if (long.TryParse(text, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out long wide)) return wide;
                return BigInteger.Parse(text, CultureInfo.InvariantCulture);
            default:
                throw new ScenarioFailure("cannot convert " + Json.Show(value));
        }
    }

    /// <summary>Converts a JSON value; <c>{"obj": label}</c> denotes a model object.</summary>
    private object? ToClr(JsonNode? value, Type type)
    {
        Type host = Nullable.GetUnderlyingType(type) ?? type;
        switch (value)
        {
            case null:
                return null;
            case JsonObject reference when reference.ContainsKey("obj"):
                return Object(reference["obj"]);
            case not null when host == typeof(object):
                return ToUntyped(value);
            case JsonValue name when host.IsEnum && name.GetValueKind() == JsonValueKind.String:
                return Enum.Parse(host, name.GetValue<string>());
            case JsonValue id when host == typeof(Guid) && id.GetValueKind() == JsonValueKind.String:
                return Guid.Parse(id.GetValue<string>());
            case JsonObject external when host != typeof(string) && !IsModelType(host):
                return external.Deserialize(host, HostJson);
            case JsonValue scalar:
                switch (scalar.GetValueKind())
                {
                    case JsonValueKind.True:
                        return true;
                    case JsonValueKind.False:
                        return false;
                    case JsonValueKind.String:
                    {
                        // A char is one UTF-16 code unit (T6).
                        string text = scalar.GetValue<string>();
                        return (Nullable.GetUnderlyingType(type) ?? type) == typeof(char) && text.Length == 1 ? text[0] : text;
                    }
                    case JsonValueKind.Number:
                    {
                        Type target = Nullable.GetUnderlyingType(type) ?? type;
                        bool integral = scalar.TryGetValue(out long whole);
                        double real = scalar.GetValue<double>();
                        if (target == typeof(long)) return integral ? whole : (long)real;
                        if (target == typeof(double)) return real;
                        if (target == typeof(float)) return (float)real;
                        if (target == typeof(int)) return integral ? (int)whole : (int)real;
                        if (target == typeof(short)) return integral ? (short)whole : (short)real;
                        if (target == typeof(byte)) return integral ? (byte)whole : (byte)real;
                        if (target == typeof(sbyte)) return integral ? (sbyte)whole : (sbyte)real;
                        if (target == typeof(decimal)) return integral ? whole : (decimal)real;
                        return integral ? (int)whole : real;
                    }
                }
                break;
        }
        throw new ScenarioFailure("cannot convert " + Json.Show(value));
    }

    // ---------------------------------------------------------------------------------------- checks

    private void Check(string path, JsonObject node)
    {
        object? actual = Resolve(path);
        // An untyped value can be a dictionary too (externals); it is compared as a value.
        if (IsMap(actual) && !node.ContainsKey("value"))
        {
            CheckMap(path, actual!, node);
            return;
        }
        if (node.ContainsKey("obj"))
        {
            object? expected = Object(node["obj"]);
            if (!ReferenceEquals(actual, expected))
            {
                throw new ScenarioFailure(path + ": expected " + Render(expected) + ", found " + Render(actual));
            }
        }
        if (node.ContainsKey("value") && !SameScalar(actual, node["value"]))
        {
            throw new ScenarioFailure(path + ": expected " + Json.Show(node["value"]) + ", found " + Render(actual));
        }
        if (node.ContainsKey("objs") || node.ContainsKey("values") || node.ContainsKey("size"))
        {
            if (actual is not IEnumerable collection || actual is string)
            {
                throw new ScenarioFailure(path + " is not a collection: " + Render(actual));
            }
            var items = collection.Cast<object?>().ToList();
            if (node.ContainsKey("size") && items.Count != Json.Int(node["size"]))
            {
                throw new ScenarioFailure(path + ": expected size " + Json.Show(node["size"]) + ", found "
                    + items.Count + " " + Render(items));
            }
            if (node["objs"] is JsonArray objs)
            {
                var expected = objs.Select(Object).ToList();
                if (!SameObjects(items, expected, Json.Bool(node["unordered"])))
                {
                    throw new ScenarioFailure(path + ": expected " + Render(expected) + ", found " + Render(items));
                }
            }
            if (node["values"] is JsonArray values && !SameValues(items, values, Json.Bool(node["unordered"])))
            {
                throw new ScenarioFailure(path + ": expected " + values.ToJsonString() + ", found " + Render(items));
            }
        }
    }

    /// <summary>Scalars in order, or in any order (each expected value matches one element).</summary>
    private static bool SameValues(List<object?> items, JsonArray expected, bool unordered)
    {
        if (items.Count != expected.Count)
        {
            return false;
        }
        var remaining = new List<object?>(items);
        foreach (var wanted in expected)
        {
            int match = -1;
            for (int j = 0; j < (unordered ? remaining.Count : Math.Min(1, remaining.Count)); j++)
            {
                if (SameScalar(remaining[j], wanted))
                {
                    match = j;
                    break;
                }
            }
            if (match < 0)
            {
                return false;
            }
            remaining.RemoveAt(match);
        }
        return true;
    }

    /// <summary>A map: <c>size</c> and <c>entries</c> (<c>[[key, value], ...]</c>) in iteration order or unordered.</summary>
    private void CheckMap(string path, object map, JsonObject node)
    {
        var entries = ((IEnumerable)map).Cast<object?>().Select(Entry).ToList();
        string rendered = "[" + string.Join(", ", entries.Select(entry => "[" + Render(entry.Key) + ", "
            + Render(entry.Value) + "]")) + "]";
        if (node.ContainsKey("size") && entries.Count != Json.Int(node["size"]))
        {
            throw new ScenarioFailure(path + ": expected size " + Json.Show(node["size"]) + ", found " + entries.Count
                + " " + rendered);
        }
        if (node["entries"] is JsonArray expected)
        {
            bool unordered = Json.Bool(node["unordered"]);
            bool same = entries.Count == expected.Count;
            foreach (var wanted in expected)
            {
                if (!same) break;
                int match = -1;
                for (int j = 0; j < (unordered ? entries.Count : Math.Min(1, entries.Count)); j++)
                {
                    if (SameScalar(entries[j].Key, wanted![0]) && SameScalar(entries[j].Value, wanted[1]))
                    {
                        match = j;
                        break;
                    }
                }
                same = match >= 0;
                if (same) entries.RemoveAt(match);
            }
            if (!same)
            {
                throw new ScenarioFailure(path + ": expected " + expected.ToJsonString() + ", found " + rendered);
            }
        }
        if (node.ContainsKey("obj") || node.ContainsKey("value") || node.ContainsKey("objs") || node.ContainsKey("values"))
        {
            throw new ScenarioFailure(path + " is a map");
        }
    }

    private static bool SameObjects(List<object?> actual, List<object?> expected, bool unordered)
    {
        if (actual.Count != expected.Count)
        {
            return false;
        }
        if (!unordered)
        {
            return actual.Zip(expected).All(pair => ReferenceEquals(pair.First, pair.Second));
        }
        var remaining = new List<object?>(expected);
        foreach (object? item in actual)
        {
            int found = remaining.FindIndex(candidate => ReferenceEquals(candidate, item));
            if (found < 0)
            {
                return false;
            }
            remaining.RemoveAt(found);
        }
        return true;
    }

    private static bool IsModelType(Type type) =>
        type.Namespace is { } ns && ns.StartsWith(PortableRunner.BaseNamespace, StringComparison.Ordinal);

    private static bool SameScalar(object? actual, JsonNode? expected)
    {
        if (expected is null || expected.GetValueKind() == JsonValueKind.Null)
        {
            return actual is null;
        }
        if (actual is null)
        {
            return false;
        }
        if (expected is JsonObject fields)
        {
            // An untyped map, or an external value in its document form.
            return actual is IDictionary map
                ? map.Count == fields.Count && fields.All(field => map.Contains(field.Key) && SameScalar(map[field.Key], field.Value))
                : SameJson(JsonSerializer.SerializeToNode(actual, actual.GetType(), HostJson), expected);
        }
        if (actual is BigInteger big)
        {
            return expected.GetValueKind() == JsonValueKind.Number
                && BigInteger.TryParse(expected.ToJsonString(), NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture,
                    out var wanted) && big == wanted;
        }
        if (actual is Enum or Guid)
        {
            return expected.GetValueKind() == JsonValueKind.String
                && (actual is Guid id ? id.ToString("D") : actual.ToString()) == expected.GetValue<string>();
        }
        switch (expected.GetValueKind())
        {
            case JsonValueKind.Number:
            {
                if (actual is not (int or long or short or byte or sbyte or uint or ulong or ushort or double or float or decimal))
                {
                    return false;
                }
                if (actual is float single)
                {
                    return single == (float)expected.GetValue<double>();
                }
                bool integral = expected.AsValue().TryGetValue(out long whole);
                return integral && actual is not double
                    ? Convert.ToInt64(actual, CultureInfo.InvariantCulture) == whole
                    : Convert.ToDouble(actual, CultureInfo.InvariantCulture) == expected.GetValue<double>();
            }
            case JsonValueKind.True:
            case JsonValueKind.False:
                return actual is bool flag && flag == (expected.GetValueKind() == JsonValueKind.True);
            case JsonValueKind.String:
                return actual is string text && text == expected.GetValue<string>()
                    || actual is char letter && letter.ToString() == expected.GetValue<string>();
            case JsonValueKind.Array:
            {
                if (actual is not IEnumerable collection || actual is string)
                {
                    return false;
                }
                var items = collection.Cast<object?>().ToList();
                var wanted = expected.AsArray();
                return items.Count == wanted.Count && items.Zip(wanted).All(pair => SameScalar(pair.First, pair.Second));
            }
            default:
                return false;
        }
    }

    private void Pairs(JsonArray paths, Action<object?, object?> check)
    {
        object? left = Resolve(Json.Text(paths[0]));
        for (int i = 1; i < paths.Count; i++)
        {
            object? right = Resolve(Json.Text(paths[i]));
            try
            {
                check(left, right);
            }
            catch (ScenarioFailure failure)
            {
                throw new ScenarioFailure(Json.Text(paths[0]) + " vs " + Json.Text(paths[i]) + ": " + failure.Message);
            }
        }
    }

    private void CheckAnnotations(string path, JsonArray expected)
    {
        IReadOnlyList<ModelAnnotation> annotations;
        if (path.Contains('.'))
        {
            var (owner, name, _) = Owner(path);
            annotations = Property(owner, name).Annotations;
        }
        else
        {
            annotations = Reflect(Resolve(path)).Annotations;
        }
        var actual = annotations.Where(annotation => !annotation.Key.StartsWith("vmf:", StringComparison.Ordinal))
            .Select(annotation => annotation.Key + "=" + annotation.Value).ToList();
        var wanted = expected.Select(pair => Json.Text(pair![0]) + "=" + Json.Text(pair[1])).ToList();
        if (!actual.SequenceEqual(wanted))
        {
            throw new ScenarioFailure(path + ": expected annotations " + List(wanted) + ", found " + List(actual));
        }
    }

    private void CheckVmfAnnotation(string path, string key, JsonObject step)
    {
        IReadOnlyList<ModelAnnotation> annotations;
        if (path.Contains('.'))
        {
            var (owner, name, _) = Owner(path);
            annotations = Property(owner, name).Annotations;
        }
        else
        {
            annotations = Reflect(Resolve(path)).Annotations;
        }
        var values = annotations.Where(annotation => annotation.Key == key).Select(annotation => annotation.Value).ToList();
        if (step["absent"] is JsonNode absent && absent.GetValue<bool>())
        {
            if (values.Count > 0)
            {
                throw new ScenarioFailure(path + ": expected no annotation '" + key + "', found " + List(values));
            }
            return;
        }
        string expected = Json.Text(step["value"]);
        if (!values.Contains(expected, StringComparer.Ordinal))
        {
            throw new ScenarioFailure(path + ": expected annotation '" + key + "'='" + expected + "', found " + List(values));
        }
    }

    // ---------------------------------------------------------------------------------------- events

    private void Listen(string path, string name, string scope, JsonObject node)
    {
        if (!events.TryGetValue(name, out var received))
        {
            events[name] = received = [];
        }
        List<(string Listener, Event Event)>? log = null;
        if (node["log"] is JsonNode logName && !calls.TryGetValue(Json.Text(logName), out log))
        {
            calls[Json.Text(logName)] = log = [];
        }
        var react = node["react"] as JsonObject;
        void Receive(List<Event> currentEvents)
        {
            foreach (var current in currentEvents)
            {
                received.Add(current);
                log?.Add((name, current));
                if (react is not null && Matches(react["when"]!.AsObject(), current))
                {
                    // the listener edits the model while the change is delivered
                    var edit = react["do"]!.AsObject();
                    Execute(Operation(edit), edit);
                }
            }
        }
        var subscription = Changes(Resolve(path)).Listen(ToEvent, ToEvent, Receive,
            scope == "local" ? ModelChangeScope.Local : ModelChangeScope.Recursive);
        subscriptions[name] = subscription;
    }

    private readonly Dictionary<string, List<(string Listener, Event Event)>> calls = new(StringComparer.Ordinal);

    private void CheckCalls(string name, JsonArray expected)
    {
        if (!calls.TryGetValue(name, out var log))
        {
            calls[name] = log = [];
        }
        var received = new List<(string Listener, Event Event)>(log);
        log.Clear();
        string rendered = "[" + string.Join(", ", received.Select(call => call.Listener + " " + call.Event.Property + " "
            + Render(call.Event.OldValue) + "->" + Render(call.Event.NewValue))) + "]";
        bool same = received.Count == expected.Count;
        for (int index = 0; same && index < received.Count; index++)
        {
            var wanted = expected[index]!.AsObject();
            same = Json.Text(wanted["listener"]) == received[index].Listener && Matches(wanted, received[index].Event);
        }
        if (!same)
        {
            throw new ScenarioFailure(name + ": expected " + expected.ToJsonString() + ", received " + rendered);
        }
    }

    private List<Event> ToEvent(ModelChange change) => change switch
    {
        ModelCollectionChange collection => CollectionEvents(change.Source, change.PropertyName, change.Kind,
            collection.Added, collection.Removed),
        _ when change.Kind == ModelChangeKind.Property => [new Event(step, change.Source, change.PropertyName, "set",
            change.OldValue, change.NewValue, [], [])],
        _ => [new Event(step, change.Source, change.PropertyName, "other", null, null, [], [])],
    };

    private List<Event> ToEvent(ReadOnlyModelChange change) => change.Kind == ModelChangeKind.Property
        ? [new Event(step, change.Source, change.PropertyName, "set", change.OldValue, change.NewValue, [], [])]
        : CollectionEvents(change.Source, change.PropertyName, change.Kind, change.Added, change.Removed);

    /// <summary>
    /// A map change becomes per-key events (removed keys, replaced keys with their new values, added keys); a set
    /// change becomes a remove and an add event; list changes stay one event.
    /// </summary>
    private List<Event> CollectionEvents(object source, string property, ModelChangeKind kind,
        IReadOnlyList<ModelCollectionEntry> added, IReadOnlyList<ModelCollectionEntry> removed)
    {
        if (kind == ModelChangeKind.Map)
        {
            var events = new List<Event>();
            void Add(string eventKind, IEnumerable<ModelCollectionEntry> entries)
            {
                var selected = entries.ToList();
                if (selected.Count > 0)
                {
                    events.Add(new Event(step, source, property, eventKind, null, null,
                        selected.Select(entry => entry.Value).ToList(), [], selected.Select(entry => entry.Key).ToList()));
                }
            }
            Add("remove", removed.Where(entry => !added.Any(other => Equals(other.Key, entry.Key))));
            Add("replace", added.Where(entry => removed.Any(other => Equals(other.Key, entry.Key))));
            Add("add", added.Where(entry => !removed.Any(other => Equals(other.Key, entry.Key))));
            return events;
        }
        if ((kind == ModelChangeKind.Set || kind == ModelChangeKind.ReferenceSet) && added.Count > 0 && removed.Count > 0)
        {
            return [CollectionEvent(source, property, [], removed), CollectionEvent(source, property, added, [])];
        }
        return [CollectionEvent(source, property, added, removed)];
    }

    /// <summary>Like Java's list events: a slot replacement carries both sides, reported with the added side.</summary>
    private Event CollectionEvent(object source, string property, IReadOnlyList<ModelCollectionEntry> added,
        IReadOnlyList<ModelCollectionEntry> removed)
    {
        string kind = added.Count > 0 && removed.Count > 0 ? "replace" : added.Count > 0 ? "add" : "remove";
        var entries = added.Count > 0 ? added : removed;
        return new Event(step, source, property, kind, null, null,
            entries.Select(entry => entry.Value).ToList(),
            entries.Where(entry => entry.Index.HasValue).Select(entry => entry.Index!.Value).ToList());
    }

    /// <summary>
    /// Normalizes the events of one step: consecutive list events that differ only in their elements are merged
    /// (bulk edits), and a chain of set events on the same property (a -> b, b -> c) becomes one event (a -> c).
    /// </summary>
    private static List<Event> Merged(List<Event> received)
    {
        var result = new List<Event>();
        foreach (var current in received)
        {
            Event? last = result.Count == 0 ? null : result[^1];
            bool sameTarget = last is not null && last.Step == current.Step && ReferenceEquals(last.Source, current.Source)
                && last.Property == current.Property && last.Kind == current.Kind;
            if (sameTarget && current.Kind is "add" or "remove")
            {
                result[^1] = last! with
                {
                    OldValue = null,
                    NewValue = null,
                    Elements = [.. last.Elements, .. current.Elements],
                    Indices = [.. last.Indices, .. current.Indices],
                    Keys = last.Keys is null && current.Keys is null ? null : [.. last.Keys ?? [], .. current.Keys ?? []],
                };
            }
            else if (sameTarget && current.Kind == "set" && Chained(last!.NewValue, current.OldValue))
            {
                result[^1] = last with { NewValue = current.NewValue, Elements = [], Indices = [] };
            }
            else
            {
                result.Add(current);
            }
        }
        return result;
    }

    private static bool Chained(object? previousNewValue, object? nextOldValue) =>
        IsModelObject(previousNewValue) || IsModelObject(nextOldValue)
            ? ReferenceEquals(previousNewValue, nextOldValue)
            : Equals(previousNewValue, nextOldValue);

    private void CheckEvents(string name, JsonObject node)
    {
        if (!events.TryGetValue(name, out var buffer))
        {
            events[name] = buffer = [];
        }
        var received = Merged([.. buffer]);
        buffer.Clear();
        if (node["ignore"] is JsonArray ignore)
        {
            received.RemoveAll(current => ignore.Any(pattern => Matches(pattern!.AsObject(), current)));
        }
        if (node.ContainsKey("count"))
        {
            if (received.Count != Json.Int(node["count"]))
            {
                throw new ScenarioFailure(name + ": expected " + Json.Show(node["count"]) + " events, received "
                    + Render(received));
            }
            return;
        }
        var expected = node["are"]!.AsArray();
        if (expected.Count != received.Count)
        {
            throw new ScenarioFailure(name + ": expected " + expected.ToJsonString() + ", received " + Render(received));
        }
        var remaining = new List<Event>(received);
        bool anyOrder = Json.Bool(node["anyOrder"]);
        foreach (var wanted in expected)
        {
            int match = -1;
            for (int j = 0; j < (anyOrder ? remaining.Count : 1); j++)
            {
                if (Matches(wanted!.AsObject(), remaining[j]))
                {
                    match = j;
                    break;
                }
            }
            if (match < 0)
            {
                throw new ScenarioFailure(name + ": expected " + expected.ToJsonString() + ", received " + Render(received));
            }
            remaining.RemoveAt(match);
        }
    }

    private bool Matches(JsonObject wanted, Event current)
    {
        if (wanted.ContainsKey("on") && !ReferenceEquals(Resolve(Json.Text(wanted["on"])), current.Source)) return false;
        if (wanted.ContainsKey("prop") && Json.Text(wanted["prop"]) != current.Property) return false;
        if (wanted.ContainsKey("kind") && Json.Text(wanted["kind"]) != current.Kind) return false;
        if (wanted.ContainsKey("old") && !SameScalar(current.OldValue, wanted["old"])) return false;
        if (wanted.ContainsKey("new") && !SameScalar(current.NewValue, wanted["new"])) return false;
        if (wanted.ContainsKey("oldObj") && !ReferenceEquals(Object(wanted["oldObj"]), current.OldValue)) return false;
        if (wanted.ContainsKey("newObj") && !ReferenceEquals(Object(wanted["newObj"]), current.NewValue)) return false;
        if (wanted.ContainsKey("values") && !SameScalar(current.Elements, wanted["values"])) return false;
        if (wanted.ContainsKey("keys") && !SameScalar(current.Keys ?? [], wanted["keys"])) return false;
        if (wanted["objs"] is JsonArray objs && !SameObjects(current.Elements, objs.Select(Object).ToList(), false))
        {
            return false;
        }
        if (wanted["index"] is JsonArray index)
        {
            return index.Select(Json.Int).SequenceEqual(current.Indices);
        }
        return true;
    }

    // ---------------------------------------------------------------------------------------- history

    private void UndoAll(string label)
    {
        ModelChanges changes = Changes(Resolve(label)).Mutable;
        changes.Stop();
        var recorded = changes.History.ToList();
        for (int i = recorded.Count - 1; i >= 0; i--)
        {
            recorded[i].Undo();
        }
        undone[label] = recorded;
    }

    // ---------------------------------------------------------------------------------------- validation

    /// <summary>
    /// Validates an object and compares the issues, model code and model path in reported order, with the expected
    /// ones: through the generated <c>Validate()</c> and through <see cref="ModelValidator"/>.
    /// </summary>
    private void CheckIssues(string path, JsonArray expected)
    {
        object root = Resolve(path) ?? throw new ScenarioFailure("cannot validate null");
        var wanted = expected.Select(issue => Json.Text(issue!["code"]) + " " + Json.Text(issue!["path"])).ToList();
        MethodInfo validate = root.GetType().GetMethod("Validate", Type.EmptyTypes)
            ?? throw new MissingMethodException(root.GetType().Name, "Validate");
        var generated = ((IEnumerable<ValidationIssue>)validate.Invoke(root, null)!)
            .Select(issue => issue.ModelCode + " " + issue.ModelPath).ToList();
        if (!generated.SequenceEqual(wanted))
        {
            throw new ScenarioFailure(path + ": expected issues " + List(wanted) + ", Validate() found " + List(generated));
        }
        var report = ModelValidator.NewBuilder(Registry(root)).Build().Validate(root);
        var validated = report.Issues.Select(issue => issue.Code + " " + issue.Path).ToList();
        if (!validated.SequenceEqual(wanted) || report.IsValid != (wanted.Count == 0))
        {
            throw new ScenarioFailure(path + ": expected issues " + List(wanted) + ", ModelValidator found "
                + List(validated) + (report.IsValid ? " (valid)" : " (invalid)"));
        }
    }

    // ---------------------------------------------------------------------------------------- rendering

    private static string List(IEnumerable<string> items) => "[" + string.Join(", ", items) + "]";

    private string Render(object? value)
    {
        switch (value)
        {
            case null:
                return "null";
            case Event e:
                return "{" + Render(e.Source) + "." + e.Property + " " + e.Kind
                    + (e.Kind == "set" ? " " + Render(e.OldValue) + "->" + Render(e.NewValue)
                        : " " + Render(e.Elements) + "@" + (e.Keys is null ? "[" + string.Join(", ", e.Indices) + "]"
                            : Render(e.Keys))) + "}";
            case string text:
                return "\"" + text + "\"";
            case IEnumerable items:
                return "[" + string.Join(", ", items.Cast<object?>().Select(Render)) + "]";
        }
        if (IsModelObject(value))
        {
            foreach (string label in labelOrder)
            {
                if (ReferenceEquals(labels[label], value))
                {
                    return label;
                }
            }
            return "<" + value.GetType().Name + ">";
        }
        return Scalar(value);
    }

    private static string Scalar(object? value) => value switch
    {
        null => "null",
        bool flag => flag ? "true" : "false",
        _ => Convert.ToString(value, CultureInfo.InvariantCulture) ?? "",
    };

    /// <summary>A textual dump of every object reachable from a label, used to prove rejected edits changed nothing.</summary>
    private string Fingerprint()
    {
        var ids = new Dictionary<object, int>(ReferenceEqualityComparer.Instance);
        var pending = new List<object>();
        var text = new StringBuilder();
        foreach (string label in labelOrder)
        {
            text.Append(label).Append('=').Append(Reference(labels[label], ids, pending)).Append(' ');
        }
        for (int i = 0; i < pending.Count; i++)
        {
            object current = pending[i];
            text.Append('#').Append(ids[current]).Append('{');
            foreach (ModelProperty property in Reflect(current).Properties)
            {
                object? value = property.Get();
                text.Append(property.Name).Append('=');
                if (value is IEnumerable items && value is not string)
                {
                    text.Append('[');
                    foreach (object? element in items)
                    {
                        text.Append(Reference(element, ids, pending)).Append(',');
                    }
                    text.Append(']');
                }
                else
                {
                    text.Append(Reference(value, ids, pending));
                }
                text.Append(';');
            }
            text.Append("} ");
        }
        return text.ToString();
    }

    private static string Reference(object? value, Dictionary<object, int> ids, List<object> pending)
    {
        if (IsModelObject(value))
        {
            if (!ids.TryGetValue(value!, out int id))
            {
                id = ids.Count;
                ids[value!] = id;
                pending.Add(value!);
            }
            return "#" + id;
        }
        return Scalar(value);
    }
}

/// <summary>
/// Edits a generated model list through its public C# API (Add, Insert, AddRange, InsertRange, RemoveAt, Clear and the
/// indexer). A read-only projection has none of these, so an edit through it is rejected like Java's unmodifiable lists.
/// </summary>
internal static class ModelLists
{
    internal static void Add(object list, object? item) => Invoke(list, "Add", 1, item);

    /// <summary>True for collections with positions (lists, ordered sets); sets and maps have none.</summary>
    internal static bool IsOrdered(object list) => list.GetType().GetMethods(BindingFlags.Public | BindingFlags.Instance)
        .Any(method => method.Name == "RemoveAt" && method.GetParameters().Length == 1);

    internal static void Insert(object list, int index, object? item) => Invoke(list, "Insert", 2, index, item);

    internal static void RemoveAt(object list, int index) => Invoke(list, "RemoveAt", 1, index);

    internal static void Clear(object list) => Invoke(list, "Clear", 0);

    internal static void Set(object list, int index, object? item)
    {
        PropertyInfo indexer = list.GetType().GetProperties(BindingFlags.Public | BindingFlags.Instance)
            .FirstOrDefault(property => property.GetIndexParameters() is [{ ParameterType: var key }] && key == typeof(int)
                && property.SetMethod is { IsPublic: true })
            ?? throw new InvalidOperationException(list.GetType().Name + " has no writable indexer");
        indexer.SetValue(list, item, [index]);
    }

    internal static void AddRange(object list, int index, List<object?> items)
    {
        Type element = ElementType(list);
        var typed = (IList)Activator.CreateInstance(typeof(List<>).MakeGenericType(element))!;
        foreach (object? item in items)
        {
            typed.Add(item);
        }
        if (index < 0)
        {
            Invoke(list, "AddRange", 1, typed);
        }
        else
        {
            Invoke(list, "InsertRange", 2, index, typed);
        }
    }

    private static Type ElementType(object list) =>
        list.GetType().GetInterfaces()
            .FirstOrDefault(i => i.IsGenericType && i.GetGenericTypeDefinition() == typeof(IList<>))
            ?.GetGenericArguments()[0]
        ?? list.GetType().GetMethods(BindingFlags.Public | BindingFlags.Instance)
            .FirstOrDefault(method => method.Name == "Add" && method.GetParameters().Length == 1)
            ?.GetParameters()[0].ParameterType
        ?? throw new InvalidOperationException(list.GetType().Name + " is not an editable list");

    internal static void Invoke(object list, string name, int arity, params object?[] arguments)
    {
        MethodInfo method = list.GetType().GetMethods(BindingFlags.Public | BindingFlags.Instance)
            .Where(candidate => candidate.Name == name && candidate.GetParameters().Length == arity)
            .OrderBy(candidate => candidate.GetParameters().Any(p => p.ParameterType == typeof(object)) ? 1 : 0)
            .FirstOrDefault()
            ?? throw new InvalidOperationException(list.GetType().Name + " does not support " + name);
        var parameters = method.GetParameters();
        for (int i = 0; i < parameters.Length; i++)
        {
            Type type = parameters[i].ParameterType;
            // Reflection would pass default(T); C# code cannot pass null for a non-nullable value type at all.
            if (arguments[i] is null && type.IsValueType && Nullable.GetUnderlyingType(type) is null)
            {
                throw new ArgumentNullException(parameters[i].Name, type.Name + " cannot hold null");
            }
        }
        method.Invoke(list, arguments);
    }
}
