"""Exercise error paths on the same live HTTP/2 channel as successful VMF calls."""
import asyncio
import sys

import grpc

from workshop import SERVICE, TIMEOUT, Workshop, catalog, request, verify


async def expect(call, *codes):
    try:
        await call
    except grpc.aio.AioRpcError as error:
        if error.code() not in codes:
            raise AssertionError(f"Expected {codes}, received {error.code()}: {error.details()}") from error
    else:
        raise AssertionError(f"Call succeeded, expected {codes}")


async def check(address):
    # Allow larger responses here so that only the server's receive limit is under test.
    limit = 4 * 1024 * 1024
    options = [("grpc.max_receive_message_length", 2 * limit)]
    async with grpc.aio.insecure_channel(address, options=options) as channel:
        client = Workshop(channel)
        raw = channel.unary_unary(SERVICE + "Edit")
        verify(await client.edit(request(8), timeout=TIMEOUT), 9)

        # A half-open stream has no response until the caller closes its request side.
        stalled = client.collect(timeout=0.5)
        await stalled.write(request(3))
        await expect(stalled, grpc.StatusCode.DEADLINE_EXCEEDED)
        await expect(client.collect(iter(()), timeout=TIMEOUT), grpc.StatusCode.INVALID_ARGUMENT)

        duplex = client.exchange(timeout=TIMEOUT)
        await duplex.write(request(1))
        verify(await duplex.read(), 2)
        if not duplex.cancel() or await duplex.code() != grpc.StatusCode.CANCELLED:
            raise AssertionError("Cancellation did not interrupt the open exchange")

        # A damaged second message must abort the whole aggregation.
        collect = channel.stream_unary(SERVICE + "Collect")
        damaged = b"\x62\x03x"
        # An empty Catalog parses successfully but violates the Workshop's shared-tool rule.
        for invalid in (damaged, b""):
            await expect(raw(invalid, timeout=TIMEOUT), grpc.StatusCode.INVALID_ARGUMENT)
            await expect(collect(iter([catalog.serialize(request(3)), invalid]), timeout=TIMEOUT),
                         grpc.StatusCode.INVALID_ARGUMENT)

        # Keep the encoded length prefix in the same varint range while adjusting the title.
        large = request(10)
        large.title = "x" * limit
        large.title = large.title[:2 * limit - len(catalog.serialize(large))]
        boundary = catalog.serialize(large)
        if len(boundary) != limit:
            raise AssertionError("Wrong boundary fixture size")
        reply = catalog.deserialize(await raw(boundary, timeout=TIMEOUT))
        verify(reply, 11)
        if reply.title != large.title:
            raise AssertionError("Truncated snapshot")
        large.title += "x"
        await expect(raw(catalog.serialize(large), timeout=TIMEOUT), grpc.StatusCode.RESOURCE_EXHAUSTED)

        # Use the same channel after each failure. Every request has its own identity scope.
        sizes = range(16)
        results = await asyncio.gather(*(client.edit(request(i), timeout=TIMEOUT) for i in sizes))
        for size, response in zip(sizes, results):
            verify(response, size + 1)
        if len({id(r.favorite) for r in results}) != len(results):
            raise AssertionError("Identity leaked across messages")
        print("Verified deadlines, cancellation, invalid streams, 4 MiB boundary and concurrent recovery.")


if __name__ == "__main__":
    asyncio.run(check(sys.argv[1]))
