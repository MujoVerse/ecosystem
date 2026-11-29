"""Champion strategy adapters; no proprietary SDK is imported or installed."""
from .context import MinePilotContextSource
from .backend import MinePilotBackend

__all__ = ["MinePilotContextSource", "MinePilotBackend"]
