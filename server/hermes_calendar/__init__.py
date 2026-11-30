"""Native Hermes plugin for the personal calendar and shift manager."""
import sys
from pathlib import Path

# The loader imports this directory under its own package name; the shared core uses top-level imports.
plugin_root = str(Path(__file__).resolve().parent)
if plugin_root not in sys.path:
    sys.path.insert(0, plugin_root)


def register(ctx):
    from calendar_core.agent_tools import register_tools

    register_tools(ctx)
