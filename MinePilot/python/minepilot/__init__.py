"""MinePilot SDK; the pack CLI stays usable with the Python standard library alone."""
from importlib import import_module

_CLIENT = {"Client", "AsyncClient", "BridgeError"}
_TYPES = {"Robot", "Observation", "Event", "RobotModel", "BodyPose", "BodyPoseFrame"}
__all__ = sorted(_CLIENT | _TYPES | {"load_recording"})


def __getattr__(name):
    if name in _CLIENT | _TYPES:
        value = getattr(import_module(".client" if name in _CLIENT else ".types", __name__), name)
        globals()[name] = value
        return value
    if name == "load_recording":
        return import_module(".recording", __name__).load_recording
    raise AttributeError(name)
