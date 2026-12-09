package dev.nate.uiagent.agent

import ai.koog.agents.core.tools.ToolRegistry
import dev.nate.uiagent.agent.tools.BackTool
import dev.nate.uiagent.agent.tools.LayoutTool
import dev.nate.uiagent.agent.tools.ReportTool
import dev.nate.uiagent.agent.tools.ScrollToFindTool
import dev.nate.uiagent.agent.tools.ScrollTool
import dev.nate.uiagent.agent.tools.TapTool
import dev.nate.uiagent.agent.tools.ToolContext
import dev.nate.uiagent.agent.tools.TypeTool
import dev.nate.uiagent.agent.tools.WaitForChangeTool
import dev.nate.uiagent.device.DeviceController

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
    return ToolRegistry {
        tool(TapTool(ctx))
        tool(TypeTool(ctx))
        tool(ScrollToFindTool(ctx))
        tool(ScrollTool(ctx))
        tool(BackTool(ctx))
        tool(WaitForChangeTool(ctx))
        tool(LayoutTool(ctx))
        tool(ReportTool(ctx))
    }
}
