package com.mojealterego.newgpt.presentation.system

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SettingsSuggest
import androidx.compose.material3.Button
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mojealterego.newgpt.domain.neuromorphic.OmegaXNeuromorphicVArch
import com.mojealterego.newgpt.domain.neuromorphic.VirtualDeadlineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import com.mojealterego.newgpt.presentation.theme.GoldCard
import com.mojealterego.newgpt.presentation.theme.PremiumScaffold

private data class SystemDomain(val id: String, val name: String, val status: String, val description: String)

private val domains = listOf(
SystemDomain("01","Cognitive OS","IMPLEMENTED","Decision cycle, capability/policy gating, runtime budgets and cognitive control."),
SystemDomain("02","Agentic Mesh","IMPLEMENTED","Local agent registry, DAG scheduling and handoff pipeline."),
SystemDomain("03","Memory OS","IMPLEMENTED","Bitemporal memory, checkpoints and memory graph primitives."),
SystemDomain("04","Knowledge / RAG","PARTIAL","Hybrid retrieval orchestration is present; production indexing remains bounded."),
SystemDomain("05","Reasoning Engine","PARTIAL","Graph-of-Thought and supervisor primitives exist; advanced reasoning is bounded."),
SystemDomain("06","Model Router","IMPLEMENTED","Provider-aware routing and local/cloud strategy selection."),
SystemDomain("07","Local AI / GGUF","IMPLEMENTED","GGUF import and llama.cpp JNI execution boundary."),
SystemDomain("08","Cloud AI","IMPLEMENTED","OpenAI, Anthropic, Gemini and OpenAI-compatible strategy layer."),
SystemDomain("09","Tool Fabric","PARTIAL","Declarative tool catalog and guarded execution boundary."),
SystemDomain("10","MCP Fabric","PARTIAL","Streamable HTTP client, gateway and approval-required adapter exist; OAuth, Agent Runtime routing and live verification remain."),
SystemDomain("11","Android Edge Runtime","IMPLEMENTED","Native Android/Compose runtime with local inference boundary."),
SystemDomain("12","Device Capabilities","PARTIAL","Safe capability contracts exist; device executors are not universally wired."),
SystemDomain("13","Security / Policy","IMPLEMENTED","Policy engine, tool-call guard and encrypted provider settings."),
SystemDomain("14","HITL / Approval","PARTIAL","Approval boundary is modeled but not every privileged path is interactive."),
SystemDomain("15","Supervisor / Verifier","IMPLEMENTED","Supervisor primitives and verification contracts."),
SystemDomain("16","Evidence Engine","IMPLEMENTED","Evidence ledger and execution audit primitives."),
SystemDomain("17","Execution / Sandbox","PARTIAL","Execution gateway exists; isolated sandbox runtime remains bounded."),
SystemDomain("18","Observability","PARTIAL","Execution audit foundation; full OpenTelemetry surface is not complete."),
SystemDomain("19","Evaluation","PARTIAL","Unit-test and evaluation primitives exist; benchmark lab remains to be expanded."),
SystemDomain("20","Evolution Lab","IMPLEMENTED","Digital genotype, bounded mutations, evolution and red-team scaffolding."),
SystemDomain("21","Voice / Realtime","PARTIAL","Creative voice integration exists; low-latency realtime pipeline is not complete."),
SystemDomain("22","Digital Human","PLANNED","Avatar/lip-sync integration boundary reserved."),
SystemDomain("23","Creative Studio","IMPLEMENTED","Voice, music, video and Canva integration surface."),
SystemDomain("24","Cinematic AI","PARTIAL","Creative orchestration surface exists; full director/editor pipeline is not complete."),
SystemDomain("25","Image / Photo","PLANNED","Dedicated visual generation/continuity runtime remains to be integrated."),
SystemDomain("26","Audio / Music","IMPLEMENTED","Music and speech generation service adapters."),
SystemDomain("27","Video","IMPLEMENTED","Video-generation adapter surface in Creative Studio."),
SystemDomain("28","Web / Research","IMPLEMENTED","Web access service and research-oriented agent contract."),
SystemDomain("29","OSINT","PARTIAL","Research capabilities are available; dedicated OSINT workflow remains bounded."),
SystemDomain("30","Code Studio","PARTIAL","Coder agent and App Builder contracts; full in-app compiler loop is not complete."),
SystemDomain("31","Agent Studio","IMPLEMENTED","Agent Builder with local persistent definitions and handoffs."),
SystemDomain("32","MCP Studio","PARTIAL","Initial endpoint/token setup, connection-state and tool-discovery UI; OAuth and approval workflows remain."),
SystemDomain("33","Workflow Studio","PARTIAL","DAG scheduler and handoff workflow primitives."),
SystemDomain("34","AI App Factory","PARTIAL","Production specification generator and AppFactory engine foundation."),
SystemDomain("35","Game Factory","PLANNED","Dedicated game-generation pipeline not yet integrated."),
SystemDomain("36","Project Workspaces","PLANNED","Persistent project-level workspace model remains to be implemented."),
SystemDomain("37","Artifact System","PARTIAL","Generated files and results are supported in individual flows; unified artifact registry remains."),
SystemDomain("38","Plugin / App Marketplace","PLANNED","Marketplace contract not yet implemented."),
SystemDomain("39","Connector System","PARTIAL","External service adapters exist; unified connector registry remains."),
SystemDomain("40","Control Center","IMPLEMENTED","Cognitive Control Center and system status surface."),
SystemDomain("41","Mobile Experience","IMPLEMENTED","Native Android Compose experience and premium NewGPT design system."),
SystemDomain("42","Web Experience","PLANNED","No separate web client is shipped in this Android artifact."),
SystemDomain("43","Release Engine","PARTIAL","CI builds release APK/AAB and debug APK; production Play signing remains external."),
SystemDomain("44","Research Lab","EXPERIMENTAL","Experimental verification, JEPA/HDC/SNN and advanced evolution concepts remain isolated."),
SystemDomain("45","Connected App Fabric","PARTIAL","Large discovery catalog and manifest contract; most entries are metadata only, without authenticated live adapters."),
SystemDomain("46","Android AppFunctions","EXPERIMENTAL","Android 16+ AppFunctions discovery/execution bridge; availability remains platform/permission dependent."),
SystemDomain("47","Cross-App Agent Runtime","PARTIAL","Agent can select connector kind, risk level and action boundary before cross-app execution."),
SystemDomain("48","Transaction Firewall","PARTIAL","Write and sensitive actions carry explicit confirmation requirements before execution."),
SystemDomain("49","Personal Context Router","PLANNED","Per-user connector permissions, account state and contextual authorization remain to be persisted."),
SystemDomain("50","Connector SDK","PARTIAL","Provider adapters can be added behind a common contract without changing the cognitive core.")
)

@Composable
fun SystemOverviewScreen(onBack: () -> Unit, onMcpStudio: () -> Unit = {}) {
    PremiumScaffold(
        selected = "Narzędzia",
        title = "NEWGPT SYSTEM",
        subtitle = "COGNITIVE OS · 50 DOMAINS",
        onBack = onBack,
        onPanel = {},
        onAgents = {},
        onMemory = {},
        onTools = {},
        onSettingsNav = {}
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                GoldCard(title = "FINAL INTEGRATION CONTROL DECK", icon = Icons.Default.SettingsSuggest) {
                    Text("Jedna mapa systemu: warstwy działające, częściowe, planowane i eksperymentalne.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(onClick = {}, label = { Text("50 DOMAINS") }, leadingIcon = { Icon(Icons.Default.AccountTree, null) })
                        AssistChip(onClick = {}, label = { Text("EDGE + CLOUD") }, leadingIcon = { Icon(Icons.Default.AutoAwesome, null) })
                    }
                    Button(onClick = onMcpStudio, modifier = Modifier.fillMaxWidth()) {
                        Text("Otwórz MCP Studio")
                    }
                }
            }
            item { NeuroDiagnosticCard() }
            items(domains, key = { it.id }) { domain ->
                GoldCard(
                    title = "${domain.id} · ${domain.name}",
                    icon = when {
                        domain.name.contains("Memory") -> Icons.Default.Memory
                        domain.name.contains("Security") -> Icons.Default.Security
                        else -> Icons.Default.SettingsSuggest
                    }
                ) {
                    Text(domain.description, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    AssistChip(
                        onClick = {},
                        label = { Text(domain.status) },
                        colors = AssistChipDefaults.assistChipColors(labelColor = MaterialTheme.colorScheme.primary)
                    )
                }
            }
        }
    }
}

@Composable
private fun NeuroDiagnosticCard() {
    val engine = remember {
        OmegaXNeuromorphicVArch(
            200.0, 256, 0.05, OmegaXNeuromorphicVArch.Mode.STATELESS_FRAME
        )
    }
    val dispatcher = remember { VirtualDeadlineDispatcher(16) }
    DisposableEffect(dispatcher) {
        onDispose { dispatcher.close() }
    }
    val coroutineScope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf("Gotowy do diagnostyki vARCH.") }
    GoldCard(title = "OMEGA-X NEUROMORPHIC · vARCH", icon = Icons.Default.Memory) {
        Text(
            "SNN LIF 16→36 · 6 podsieci P/E/Sparse · R3Mem · kolejka P/E. " +
                "Diagnostyka bez promptów, kluczy API i dokumentów.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(enabled = !busy, onClick = {
            if (!busy) {
                busy = true
                coroutineScope.launch {
                    try {
                        val receipt = withContext(Dispatchers.IO) {
                            val runtime = Runtime.getRuntime()
                            val memory = (
                                (runtime.totalMemory() - runtime.freeMemory()).toDouble() /
                                    runtime.totalMemory().coerceAtLeast(1)
                                ).coerceIn(0.0, 1.0)
                            val cpu = (runtime.availableProcessors() / 16.0).coerceIn(0.0, 1.0)
                            val signals = DoubleArray(16) { i -> if (i % 2 == 0) memory else cpu }
                            dispatcher.submit(
                                VirtualDeadlineDispatcher.Lane.P_CRITICAL,
                                100L,
                                750.0
                            ) {
                                engine.execute(
                                    signals,
                                    OmegaXNeuromorphicVArch.Telemetry(0.75, 3.2, 0.8),
                                    "newgpt:system:diagnostic", 0L
                                )
                            }.get(2, TimeUnit.SECONDS)
                        }
                        val frame = receipt.value
                        output = if (receipt.outcome != VirtualDeadlineDispatcher.Outcome.COMPLETE ||
                            frame == null) {
                            "Wynik odrzucony: ${receipt.outcome}"
                        } else {
                            "${frame.status} · ${frame.elapsedMs} ms · " +
                                "36 wartości · energia ${frame.energy} · " +
                                "R3Mem ${frame.cacheEntries} · trafienia ${frame.hits}"
                        }
                    } catch (error: Exception) {
                        output = "Diagnostyka: ${error.message ?: error.javaClass.simpleName}"
                    } finally {
                        busy = false
                    }
                }
            }
        }) {
            Text(if (busy) "Obliczanie..." else "Uruchom klatkę vARCH")
        }
        Text(output, style = MaterialTheme.typography.bodySmall)
    }
}
