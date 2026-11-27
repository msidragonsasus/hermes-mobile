"""Hermes entry point: read-only Chat tools and accepted-run career coaching tools."""
import sys
from pathlib import Path

plugin_root = str(Path(__file__).resolve().parent)
if plugin_root not in sys.path:
    sys.path.insert(0, plugin_root)


def register(ctx):
    from career_core.coach_skills import register_skills
    from career_core.coach_tools import RUNTIME_TOOLS, company_data_hub, register_tools
    from career_core.company_data_tools import register_company_data_skill, register_company_data_tools
    # Share the company-data tools with the coach without pulling in the full career toolset.
    try:
        from toolsets import create_custom_toolset
    except ModuleNotFoundError as error:
        if error.name != "toolsets":
            raise
    else:
        create_custom_toolset("career_coach", "就活コーチと企業データ置き場", tools=list(RUNTIME_TOOLS))

    register_skills(ctx)
    register_company_data_skill(ctx)
    register_company_data_tools(ctx.register_tool, hub_factory=company_data_hub)
    from career_core.native_coach import register_native, native_store
    from career_core.coach_consult import register_consultations
    register_tools(ctx, store_factory=native_store)
    register_native(ctx)
    register_consultations(ctx)
    from career_core.mypage_agent import register_tools as register_mypage_tools
    register_mypage_tools(ctx)
    from career_core.agent_tools import register_career_tools
    register_career_tools(ctx.register_tool)
