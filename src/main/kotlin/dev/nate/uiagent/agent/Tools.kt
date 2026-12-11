package dev.nate.uiagent.agent

import ai.koog.agents.core.tools.ToolRegistry
import dev.nate.uiagent.agent.tools.BackTool
import dev.nate.uiagent.agent.tools.FocusTool
import dev.nate.uiagent.agent.tools.LayoutTool
import dev.nate.uiagent.agent.tools.PressTool
import dev.nate.uiagent.agent.tools.RemoteTypeTool
import dev.nate.uiagent.agent.tools.ReportTool
import dev.nate.uiagent.agent.tools.ScrollToFindTool
import dev.nate.uiagent.agent.tools.ScrollTool
import dev.nate.uiagent.agent.tools.TapTool
import dev.nate.uiagent.agent.tools.ToolContext
import dev.nate.uiagent.agent.tools.TypeTool
import dev.nate.uiagent.agent.tools.WaitForChangeTool
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.device.RemoteController

internal class StepGate {
    var pendingCriterion: String? = null

    companion object {
        fun expectedResult(criterion: String) =
            "\n\nEXPECTED RESULT: $criterion\n" +
                "Judge this from the layout diffs when you report — do not take extra actions to " +
                "make it true. If the command's own effect does not satisfy it, report FAILED."

        fun reportDeflection(criterion: String) =
            "Before finishing, judge the EXPECTED RESULT: $criterion\n" +
                "Judge it from the layout diffs so far, without further actions, then call report() again."
    }
}

internal fun deviceToolRegistry(controller: DeviceController, gate: StepGate, log: TurnLog): ToolRegistry {
    val ctx = ToolContext(controller, gate, log)
    return controller.remote?.let { remoteTools(ctx, it) } ?: touchTools(ctx)
}

private fun touchTools(ctx: ToolContext) = ToolRegistry {
    tool(TapTool(ctx))
    tool(TypeTool(ctx))
    tool(ScrollToFindTool(ctx))
    tool(ScrollTool(ctx))
    tool(BackTool(ctx))
    tool(WaitForChangeTool(ctx))
    tool(LayoutTool(ctx))
    tool(ReportTool(ctx))
}

private fun remoteTools(ctx: ToolContext, remote: RemoteController) = ToolRegistry {
    tool(FocusTool(ctx, remote))
    tool(PressTool(ctx, remote))
    tool(RemoteTypeTool(ctx, remote))
    tool(WaitForChangeTool(ctx))
    tool(LayoutTool(ctx))
    tool(ReportTool(ctx))
}
