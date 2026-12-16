"""Exercise the same VMF graph over synchronous grpcio and grpc.aio channels."""
import asyncio
import math
import sys

import grpc

from eu.mihosoft.vmf.portable.documents.model import Catalog, Item, ModelSnapshot, Part, Section, Tool
from vmf_grpc import Marshaller

SERVICE = "/vmf.workshop.Workshop/"
TIMEOUT = 15
catalog = Marshaller(Catalog, ModelSnapshot.registry)
item = Marshaller(Item, ModelSnapshot.registry)


class Workshop:
    def __init__(self, channel):
        options = dict(request_serializer=catalog.serialize, response_deserializer=catalog.deserialize)
        self.edit = channel.unary_unary(SERVICE + "Edit", **options)
        self.watch = channel.unary_stream(SERVICE + "Watch", **options)
        self.collect = channel.stream_unary(SERVICE + "Collect", **options)
        self.exchange = channel.stream_stream(SERVICE + "Exchange", **options)
        self.adjust = channel.unary_unary(SERVICE + "Adjust", request_serializer=item.serialize,
                                          response_deserializer=item.deserialize)


def request(size):
    tool = Tool(size=size)
    return Catalog(main=Section(items=[tool]), favorite=tool, highlights=[tool, tool],
                   active=False, count=0, optional=0, serial=9007199254740993, ratio=-0.0)


def verify(c, size):
    tool = c.favorite
    assert isinstance(tool, Tool) and tool.size == size
    assert len(c.main.items) == 1 and c.main.items[0] is tool
    assert len(c.highlights) == 2 and all(entry is tool for entry in c.highlights)
    assert c.active is False and c.count == c.optional == 0
    assert c.serial == 9007199254740993 and c.ratio == 0 and math.copysign(1, c.ratio) < 0


def verify_stream(replies, sizes):
    assert len(replies) == len(sizes)
    for reply, size in zip(replies, sizes):
        verify(reply, size)


def check(address):
    with grpc.insecure_channel(address) as channel:
        client = Workshop(channel)
        verify(client.edit(request(17), timeout=TIMEOUT), 18)
        verify_stream(list(client.watch(request(17), timeout=TIMEOUT)), [18, 19])
        verify(client.collect(iter([request(17), request(23)]), timeout=TIMEOUT), 40)
        replies = client.exchange(iter([request(17), request(23)]), timeout=TIMEOUT)
        verify_stream(list(replies), [18, 24])
        adjusted = client.adjust(Tool(size=17), timeout=TIMEOUT)
        assert isinstance(adjusted, Tool) and adjusted.size == 18
        try:
            client.adjust(Part(), timeout=TIMEOUT)
        except grpc.RpcError as error:
            assert error.code() == grpc.StatusCode.INVALID_ARGUMENT
        else:
            raise AssertionError("Server accepted a Part")
    print("Python verified all four RPC shapes, the Item variant and invalid input.")


async def check_async(address):
    async with grpc.aio.insecure_channel(address) as channel:
        client = Workshop(channel)
        verify(await client.edit(request(17), timeout=TIMEOUT), 18)
        verify_stream([r async for r in client.watch(request(17), timeout=TIMEOUT)], [18, 19])
        verify(await client.collect(iter([request(17), request(23)]), timeout=TIMEOUT), 40)
        replies = client.exchange(iter([request(17), request(23)]), timeout=TIMEOUT)
        verify_stream([r async for r in replies], [18, 24])
        adjusted = await client.adjust(Tool(size=17), timeout=TIMEOUT)
        assert isinstance(adjusted, Tool) and adjusted.size == 18
    print("grpc.aio verified all four RPC shapes and the Item variant.")


if __name__ == "__main__":
    check(sys.argv[1])
    asyncio.run(check_async(sys.argv[1]))
