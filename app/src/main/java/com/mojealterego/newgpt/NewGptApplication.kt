package com.mojealterego.newgpt

import android.app.Application
import com.mojealterego.newgpt.data.remote.mcp.WorkspaceMcpToolAdapter
import com.mojealterego.newgpt.domain.cognitive.ToolExecutionGateway
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class NewGptApplication : Application() {
    @Inject lateinit var toolExecutionGateway: ToolExecutionGateway
    @Inject lateinit var workspaceMcpToolAdapter: WorkspaceMcpToolAdapter

    override fun onCreate() {
        super.onCreate()
        toolExecutionGateway.register(workspaceMcpToolAdapter)
    }
}
