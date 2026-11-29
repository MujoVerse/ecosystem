"""ONNX tensor signatures only, stdlib, no inference or optional dependencies.

Field numbers follow onnx v1.19.1 onnx/onnx.proto3. ORT validates operators when
the session is initialized; pack validation checks the graph's declared ABI.
"""
from .packs import require


def _fields(message):
    require(isinstance(message, (bytes, bytearray, memoryview)), "policy", "ONNX expected message")
    data = memoryview(message)
    offset = 0

    def varint():
        nonlocal offset
        value = 0
        for shift in range(0, 64, 7):
            require(offset < len(data), "policy", "truncated ONNX varint")
            byte = data[offset]
            offset += 1
            value |= (byte & 127) << shift
            if not byte & 128:
                return value
        require(False, "policy", "invalid ONNX varint")

    result = []
    while offset < len(data):
        tag = varint()
        number, wire = tag >> 3, tag & 7
        require(number > 0 and wire in (0, 1, 2, 5), "policy", "invalid ONNX field/wire")
        if wire == 0:
            value = varint()
        else:
            size = varint() if wire == 2 else 8 if wire == 1 else 4
            require(size <= len(data) - offset, "policy", "truncated ONNX field")
            value = data[offset:offset + size]
            offset += size
        result.append((number, value))
    return result


def _one(message, number):
    values = [value for field, value in _fields(message) if field == number]
    require(len(values) == 1, "policy", f"ONNX missing/duplicate field {number}")
    return values[0]


def _message(parent, number):
    value = _one(parent, number)
    require(isinstance(value, memoryview), "policy", "ONNX expected message")
    return value


def _tensors(graph, number):
    tensors = {}
    for field, value in _fields(graph):
        if field != number:
            continue
        try:
            name = bytes(_message(value, 1)).decode("utf-8")
        except UnicodeDecodeError:
            require(False, "policy", "invalid ONNX tensor name")
        tensor = _message(_message(value, 2), 1)
        dtype = _one(tensor, 1)
        shape = [_one(d, 1) for field, d in _fields(_message(tensor, 2)) if field == 1]
        require(all(type(d) is int and d > 0 for d in shape), "policy", "ONNX requires fixed positive dimensions")
        require(name and name not in tensors, "policy", "ONNX duplicate tensor name")
        tensors[name] = (dtype, shape)
    return tensors


def validate_signature(model, spec):
    graph = _message(model, 7)
    network = spec["models"][0]
    from ._phase_spec import output_width
    output_shape = [output_width(spec)]
    if len(network["input_shape"]) == 2:
        output_shape.insert(0, 1)
    for number, direction, shape in ((11, "input", network["input_shape"]), (12, "output", output_shape)):
        tensors = _tensors(graph, number)
        require(set(tensors) == {network[direction]}, "policy", f"ONNX {direction} tensor names")
        dtype, actual_shape = tensors[network[direction]]
        require(dtype == 1, "policy", f"ONNX {direction} dtype must be float32")
        require(actual_shape == shape, "policy", f"ONNX {direction} shape")
