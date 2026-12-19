"""Canonical V1 floating point text shared by both journal encodings."""

import math
import struct


def _hex(value: float, single: bool) -> str:
    if single:
        value = struct.unpack(">f", struct.pack(">f", value))[0]
    if not math.isfinite(value):
        return "NaN" if math.isnan(value) else ("Infinity" if value > 0 else "-Infinity")
    if single and 0 < abs(value) < 2**-126:
        sign = "-" if value < 0 else ""
        fraction = f"{int(abs(value) * 2**150):06x}".rstrip("0")
        return f"{sign}0x0.{fraction}p-126"
    mantissa, exponent = float(value).hex().split("p")
    mantissa = mantissa.rstrip("0")
    return mantissa + ("0" if mantissa.endswith(".") else "") + "p" + str(int(exponent))
