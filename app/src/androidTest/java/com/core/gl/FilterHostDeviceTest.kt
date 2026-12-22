package com.core.gl

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.core.engine.LaunchContract
import com.core.ethornell.EthornellActivity
import com.core.ethornell.EthornellDispatchRegistry
import com.core.ethornell.EthornellPaths
import com.core.fvp.FvpActivity
import com.core.fvp.FvpLaunchContract
import com.core.nativeplugin.NativeRuntimePack
import com.core.sena.SenaActivity
import com.core.sena.SenaLaunchContract
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Launch-only probe. Inspect the actual presentation separately in the remote engine process. */
class FilterHostDeviceTest {
    @Test
    fun launchIsolatedCopy() {
        val args = InstrumentationRegistry.getArguments()
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(app.packageName == "com.tyranor.next.filterreview" && args.getString("filter_test") == "true")
        val host = requireNotNull(args.getString("host"))
        val root = File(requireNotNull(args.getString("sample_copy"))).canonicalFile
        require(root.isDirectory && root.canWrite())
        val path = root.path
        val identity = Uri.fromFile(root).toString()
        val intent = Intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pack = when (host) {
            "sena" -> {
                intent.setClass(app, SenaActivity::class.java)
                SenaLaunchContract.write(intent, path, identity, path, "sjis", "jp", false, false)
                NativeRuntimePack.PACK_SENA
            }
            "bgi" -> {
                intent.setClass(app, EthornellActivity::class.java)
                    .putExtra(LaunchContract.ROOT_URI, identity)
                    .putExtra(LaunchContract.PATH, path)
                    .putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_ETHORNELL)
                    .putExtra(LaunchContract.ETHORNELL_USER_DATA_DIR, EthornellPaths.gameUserDataDir(root).path)
                NativeRuntimePack.PACK_ETHORNELL
            }
            "fvp" -> {
                intent.setClass(app, FvpActivity::class.java)
                FvpLaunchContract.write(intent, path, identity, path, "sjis", true, true, "")
                NativeRuntimePack.PACK_FVP
            }
            else -> error("Unknown host")
        }
        assertTrue(NativeRuntimePack.ensure(app, pack))
        args.getString("filter_id")?.let { id ->
            val chain = GraphicsFilterChain.of(listOf(GraphicsFilterChain.Step(id, true)))
            intent.putExtra(LaunchContract.GRAPHICS_FILTER_CHAIN, chain.encode())
                .putExtra(LaunchContract.GRAPHICS_FILTER_ENABLED, true)
                .putExtra(LaunchContract.GRAPHICS_FILTER_ANALYZER, true)
        }
        val token = if (host == "bgi") EthornellDispatchRegistry.issue(app.filesDir, identity) else null
        if (token != null) intent.putExtra(LaunchContract.ETHORNELL_DISPATCH_TOKEN, token)
        try {
            app.startActivity(intent)
        } catch (failure: RuntimeException) {
            if (token != null) EthornellDispatchRegistry.revokeUnclaimed(app.filesDir, token, identity)
            throw failure
        }
        SystemClock.sleep(15000)
    }
}
