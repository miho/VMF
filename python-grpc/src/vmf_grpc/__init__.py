"""VMF Protobuf callbacks for grpcio channels and method handlers, including grpc.aio."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Generic, TypeVar

from vmf_runtime import ReferenceMode, SnapshotProtobuf, SnapshotRegistry

T = TypeVar("T")


@dataclass(frozen=True)
class Marshaller(Generic[T]):
    """Encode one graph per message with the declared VMF type at both ends."""

    root_type: type[T]
    registry: SnapshotRegistry
    references: ReferenceMode = "ids"
    max_bytes: int = 16 * 1024 * 1024
    max_depth: int = 100

    def serialize(self, message: T) -> bytes:
        """Pass as request_serializer on a channel or response_serializer on a handler."""
        return SnapshotProtobuf.write(message, self.registry, declared_type=self.root_type,
                                      references=self.references, max_bytes=self.max_bytes, max_depth=self.max_depth)

    def deserialize(self, data: bytes) -> T:
        """Pass as response_deserializer on a channel or request_deserializer on a handler."""
        return SnapshotProtobuf.read(data, self.root_type, self.registry, references=self.references,
                                     max_bytes=self.max_bytes, max_depth=self.max_depth)


__all__ = ["Marshaller"]
