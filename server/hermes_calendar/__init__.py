"""Native Hermes plugin for the personal calendar and shift manager."""


def register(ctx):
    from .calendar_core.agent_tools import register_tools

    register_tools(ctx)
