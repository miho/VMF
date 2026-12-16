using System.Net;
using Eu.Mihosoft.Vmf.Portable.Documents;
using Grpc.AspNetCore.Server.Model;
using Grpc.Core;
using Grpc.Net.Client;
using Microsoft.AspNetCore.Server.Kestrel.Core;
using Mihosoft.Vmf.Grpc;

if (args[0] == "serve")
{
    var builder = WebApplication.CreateSlimBuilder();
    builder.Logging.ClearProviders();
    builder.WebHost.ConfigureKestrel(server =>
        server.Listen(IPAddress.Loopback, 0, listen => listen.Protocols = HttpProtocols.Http2));
    builder.Services.AddGrpc();
    builder.Services.AddSingleton<IServiceMethodProvider<Workshop>, Workshop>();
    await using var app = builder.Build();
    app.MapGrpcService<Workshop>();
    await app.StartAsync();
    await File.WriteAllTextAsync(args[1], new Uri(app.Urls.Single()).Port.ToString());
    await Console.In.ReadLineAsync();
    await app.StopAsync();
}
else
{
    using var channel = GrpcChannel.ForAddress("http://" + args[1]);
    await Workshop.CheckAsync(channel.CreateCallInvoker());
}

internal sealed class Workshop : IServiceMethodProvider<Workshop>
{
    private const string Service = "vmf.workshop.Workshop";
    private static readonly Marshaller<Catalog> CatalogRequest = VmfGrpcMarshallers.ForRequest<Catalog>(ModelSnapshot.Registry);
    private static readonly Marshaller<Item> ItemRequest = VmfGrpcMarshallers.ForRequest<Item>(ModelSnapshot.Registry);
    private static readonly Marshaller<Catalog> CatalogCodec = VmfGrpcMarshallers.ForType<Catalog>(ModelSnapshot.Registry);
    private static readonly Marshaller<Item> ItemCodec = VmfGrpcMarshallers.ForType<Item>(ModelSnapshot.Registry);
    private static readonly Method<Catalog, Catalog> Edit = new(MethodType.Unary, Service, "Edit", CatalogRequest, CatalogCodec);
    private static readonly Method<Catalog, Catalog> Watch = new(MethodType.ServerStreaming, Service, "Watch", CatalogRequest, CatalogCodec);
    private static readonly Method<Catalog, Catalog> Collect = new(MethodType.ClientStreaming, Service, "Collect", CatalogRequest, CatalogCodec);
    private static readonly Method<Catalog, Catalog> Exchange = new(MethodType.DuplexStreaming, Service, "Exchange", CatalogRequest, CatalogCodec);
    private static readonly Method<Item, Item> Adjust = new(MethodType.Unary, Service, "Adjust", ItemRequest, ItemCodec);

    private static Tool SharedTool(Catalog catalog)
    {
        if (catalog.Favorite is not Tool tool || catalog.Main?.Items.Count != 1
            || !ReferenceEquals(tool, catalog.Main.Items[0]) || catalog.Highlights.Count != 2
            || !catalog.Highlights.All(entry => ReferenceEquals(tool, entry)))
            throw new RpcException(new Status(StatusCode.InvalidArgument, "Expected one shared tool"));
        return tool;
    }

    private static Catalog Increment(Catalog catalog)
    {
        SharedTool(catalog).Size++;
        return catalog;
    }

    public void OnServiceMethodDiscovery(ServiceMethodProviderContext<Workshop> context)
    {
        context.AddUnaryMethod(Edit, [], (_, request, _) => Task.FromResult(Increment(request)));
        context.AddServerStreamingMethod(Watch, [], async (_, request, replies, _) =>
        {
            await replies.WriteAsync(Increment(request));
            await replies.WriteAsync(Increment(request));
        });
        context.AddClientStreamingMethod(Collect, [], async (_, stream, call) =>
        {
            Catalog? last = null;
            int sum = 0;
            await foreach (var request in stream.ReadAllAsync(call.CancellationToken))
            {
                sum += SharedTool(request).Size;
                last = request;
            }
            if (last == null) throw new RpcException(new Status(StatusCode.InvalidArgument, "Empty stream"));
            SharedTool(last).Size = sum;
            return last;
        });
        context.AddDuplexStreamingMethod(Exchange, [], async (_, stream, replies, call) =>
        {
            await foreach (var request in stream.ReadAllAsync(call.CancellationToken))
                await replies.WriteAsync(Increment(request));
        });
        context.AddUnaryMethod(Adjust, [], (_, item, _) =>
        {
            if (item is not Tool tool)
                throw new RpcException(new Status(StatusCode.InvalidArgument, "Expected a tool"));
            tool.Size++;
            return Task.FromResult(item);
        });
    }

    private static Catalog Request(int size)
    {
        var tool = new Tool { Size = size };
        var data = new Catalog
        {
            Main = new Section(), Favorite = tool, Optional = 0, Ratio = -0.0, Serial = 9007199254740993L
        };
        data.Main.Items.Add(tool);
        data.Highlights.Add(tool);
        data.Highlights.Add(tool);
        return data;
    }

    private static void Verify(Catalog result, int size)
    {
        if (SharedTool(result).Size != size || result.Active || result.Count != 0 || result.Optional != 0
            || result.Serial != 9007199254740993L || !double.IsNegative(result.Ratio) || result.Ratio != 0)
            throw new InvalidDataException("Unexpected result");
    }

    public static async Task CheckAsync(CallInvoker client)
    {
        MarshallerChecks.Run(Request(17));
        var options = new CallOptions(deadline: DateTime.UtcNow.AddSeconds(15));
        using var edit = client.AsyncUnaryCall(Edit, null, options, Request(17));
        Verify(await edit.ResponseAsync, 18);

        using var watch = client.AsyncServerStreamingCall(Watch, null, options, Request(17));
        int size = 18;
        await foreach (var update in watch.ResponseStream.ReadAllAsync()) Verify(update, size++);
        if (size != 20) throw new InvalidDataException("Wrong number of updates");

        using var collect = client.AsyncClientStreamingCall(Collect, null, options);
        await collect.RequestStream.WriteAsync(Request(17));
        await collect.RequestStream.WriteAsync(Request(23));
        await collect.RequestStream.CompleteAsync();
        Verify(await collect.ResponseAsync, 40);

        using var exchange = client.AsyncDuplexStreamingCall(Exchange, null, options);
        foreach (int value in new[] { 17, 23 })
        {
            await exchange.RequestStream.WriteAsync(Request(value));
            if (!await exchange.ResponseStream.MoveNext()) throw new InvalidDataException("Missing response");
            Verify(exchange.ResponseStream.Current, value + 1);
        }
        await exchange.RequestStream.CompleteAsync();
        if (await exchange.ResponseStream.MoveNext()) throw new InvalidDataException("Extra response");

        using var adjust = client.AsyncUnaryCall(Adjust, null, options, (Item)new Tool { Size = 17 });
        if (await adjust.ResponseAsync is not Tool { Size: 18 }) throw new InvalidDataException("Invalid Item variant");
        Console.WriteLine(".NET client verified all four RPC shapes and the declared Item variant.");
    }
}
