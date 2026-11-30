"""Host stub types imported by test-suite and vmf-jackson stock models."""

from __future__ import annotations

from typing import Any, Protocol


class JavaList:
    def __init__(self) -> None:
        self.items: list[Any] = []


class ModelAction(Protocol):
    def run(self) -> None: ...


class Image:
    def __init__(self) -> None:
        self.width: int = 0


class BufferedImage(Image):
    def __init__(self) -> None:
        super().__init__()
        self.pixels: list[int] = []


class DocumentRevision:
    def __init__(self, number: int) -> None:
        self.number = number


class StringBuilder:
    def __init__(self) -> None:
        self.text: str = ""


class JavaException:
    def __init__(self, message: str | None) -> None:
        self.message = message


class JavaMap:
    def __init__(self) -> None:
        self.entries: dict[str, Any] = {}
