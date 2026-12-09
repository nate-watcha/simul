package dev.nate.uiagent.web

import dev.nate.uiagent.Defaults
import dev.nate.uiagent.Trace
import dev.nate.uiagent.device.ActionListener
import dev.nate.uiagent.device.AdbDevice
import dev.nate.uiagent.device.Device
import dev.nate.uiagent.device.DeviceController
import dev.nate.uiagent.device.DeviceMeter
import dev.nate.uiagent.device.LayoutServerOverAdb

class DeviceStack(
    app: String?,
    trace: Trace = Trace.DISABLED,
    scrollLimit: Int = Defaults.MAX_SCROLL_ROUNDS,
    listener: ActionListener? = null,
    device: Device? = null,
    serial: String? = null,
) : AutoCloseable {
    private val cdp = CdpClient(serial = serial)
    private val meter = DeviceMeter()

    val controller: DeviceController = DeviceController(
        device = device ?: WebAwareDevice(
            AdbDevice(
                onCommand = { argv -> trace.event("exec") { it["argv"] = argv.joinToString(" ") } },
                onIdleRefused = meter::idleRefused,
                serial = serial,
                layoutServer = LayoutServerOverAdb(serial ?: System.getenv("ANDROID_SERIAL")),
            ),
            cdp,
            app,
        ),
        trace = trace,
        maxScrollRounds = scrollLimit,
        listener = listener,
        app = app,
        meter = meter,
    )

    override fun close() = cdp.close()
}
