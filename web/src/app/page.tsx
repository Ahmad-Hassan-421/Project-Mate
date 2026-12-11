"use client";

import React, { useCallback, useEffect, useMemo, useState } from "react";
import {
  Activity,
  AlertTriangle,
  Bot,
  CheckCircle2,
  ChevronRight,
  Cpu,
  FileText,
  FolderKanban,
  Globe,
  Hash,
  KeyRound,
  Lock,
  Mail,
  Mic,
  Monitor,
  Pause,
  Play,
  Plus,
  RefreshCw,
  Send,
  Shield,
  Sparkles,
  Terminal,
  Trash2,
  XCircle,
} from "lucide-react";
import { api, WorkspaceData } from "@/lib/api";

type CenterTab = "chat" | "tasks" | "make" | "control";
type TaskFilter = "active" | "waiting_on_user" | "suggested_done" | "done";

export default function MateWorkspacePage() {
  const [workspace, setWorkspace] = useState<WorkspaceData | null>(null);
  const [selectedAgentId, setSelectedAgentId] = useState("agt_primary");
  const [selectedChannelId, setSelectedChannelId] = useState("chn_general");
  const [activeTab, setActiveTab] = useState<CenterTab>("chat");
  const [messages, setMessages] = useState<any[]>([]);
  const [tasks, setTasks] = useState<any[]>([]);
  const [approvals, setApprovals] = useState<any[]>([]);
  const [artifacts, setArtifacts] = useState<any[]>([]);
  const [memories, setMemories] = useState<any[]>([]);
  const [rules, setRules] = useState<any[]>([]);
  const [vaultSecrets, setVaultSecrets] = useState<any[]>([]);
  const [connectors, setConnectors] = useState<any[]>([]);
  const [audit, setAudit] = useState<{ daily_spent_usd: number; total_tokens: number; logs: any[] }>({
    daily_spent_usd: 0,
    total_tokens: 0,
    logs: [],
  });
  const [sandboxSessions, setSandboxSessions] = useState<any[]>([]);
  const [activeTakeover, setActiveTakeover] = useState<any | null>(null);

  const [composer, setComposer] = useState("");
  const [autocompleteItems, setAutocompleteItems] = useState<{ command: string; usage: string; description: string }[]>([]);
  const [sending, setSending] = useState(false);
  const [errorBanner, setErrorBanner] = useState<string | null>(null);
  const [taskFilter, setTaskFilter] = useState<TaskFilter>("active");
  const [selectedArtifactId, setSelectedArtifactId] = useState<string | null>(null);
  const [artifactDraft, setArtifactDraft] = useState("");
  const [approvalEditMap, setApprovalEditMap] = useState<Record<string, string>>({});

  // Quick forms
  const [newAgentName, setNewAgentName] = useState("");
  const [newChannelName, setNewChannelName] = useState("");
  const [vaultLabel, setVaultLabel] = useState("");
  const [vaultDomain, setVaultDomain] = useState("");
  const [vaultUser, setVaultUser] = useState("");
  const [vaultPass, setVaultPass] = useState("");
  const [browseUrl, setBrowseUrl] = useState("https://github.com/login");
  const [browseGoal, setBrowseGoal] = useState("Inspect dashboard");

  const refreshAll = useCallback(async () => {
    try {
      const ws = await api.getWorkspace();
      setWorkspace(ws);
      setErrorBanner(null);
      const [msgRes, tskRes, aprRes, artRes, memRes, rulRes, vltRes, conRes, audRes, sbxRes] = await Promise.all([
        api.getMessages(selectedChannelId).catch(() => ({ messages: [] })),
        api.getTasks().catch(() => ({ tasks: [] })),
        api.getApprovals().catch(() => ({ approvals: [] })),
        api.getArtifacts().catch(() => ({ artifacts: [] })),
        api.getMemories().catch(() => ({ memories: [] })),
        api.getRules().catch(() => ({ rules: [] })),
        api.getVault().catch(() => ({ secrets: [] })),
        api.getConnectors().catch(() => ({ connectors: [] })),
        api.getAudit().catch(() => ({ daily_spent_usd: 0, total_tokens: 0, logs: [] })),
        api.getSandboxSessions().catch(() => ({ sessions: [] })),
      ]);
      setMessages(msgRes.messages);
      setTasks(tskRes.tasks);
      setApprovals(aprRes.approvals);
      setArtifacts(artRes.artifacts);
      setMemories(memRes.memories);
      setRules(rulRes.rules);
      setVaultSecrets(vltRes.secrets);
      setConnectors(conRes.connectors);
      setAudit(audRes);
      setSandboxSessions(sbxRes.sessions);
    } catch (e: any) {
      setErrorBanner(`Backend API unreachable (${e?.message || "connection error"}). Start FastAPI or set NEXT_PUBLIC_API_URL.`);
    }
  }, [selectedChannelId]);

  useEffect(() => {
    refreshAll();
    const timer = setInterval(refreshAll, 10000);
    return () => clearInterval(timer);
  }, [refreshAll]);

  useEffect(() => {
    if (composer.startsWith("/")) {
      api.autocomplete(composer).then((r) => setAutocompleteItems(r.items.slice(0, 6))).catch(() => setAutocompleteItems([]));
    } else {
      setAutocompleteItems([]);
    }
  }, [composer]);

  const activeAgent = useMemo(
    () => workspace?.agents.find((a) => a.id === selectedAgentId) || workspace?.agents[0] || null,
    [workspace, selectedAgentId]
  );

  const agentChannels = useMemo(
    () => (workspace?.channels || []).filter((c) => c.agent_id === (activeAgent?.id || "agt_primary")),
    [workspace, activeAgent]
  );

  const selectedArtifact = useMemo(
    () => artifacts.find((a) => a.id === selectedArtifactId) || artifacts[0] || null,
    [artifacts, selectedArtifactId]
  );

  useEffect(() => {
    if (selectedArtifact) {
      setArtifactDraft(selectedArtifact.content || "");
    }
  }, [selectedArtifact]);

  const handleSend = async (e?: React.FormEvent) => {
    if (e) e.preventDefault();
    const text = composer.trim();
    if (!text || sending) return;
    setSending(true);
    setComposer("");
    setAutocompleteItems([]);
    try {
      await api.sendMessage(activeAgent?.id || "agt_primary", selectedChannelId, text);
      await refreshAll();
    } catch (err: any) {
      setErrorBanner(err?.message || "Failed to send message");
    } finally {
      setSending(false);
    }
  };

  const startVoiceDictation = () => {
    const SpeechRec = (window as any).SpeechRecognition || (window as any).webkitSpeechRecognition;
    if (!SpeechRec) {
      setErrorBanner("Browser Web Speech API not available in this browser; type or use mobile app voice mode.");
      return;
    }
    const rec = new SpeechRec();
    rec.lang = "en-US";
    rec.onresult = (evt: any) => {
      const transcript = evt.results?.[0]?.[0]?.transcript || "";
      if (transcript) setComposer((prev) => (prev ? `${prev} ${transcript}` : transcript));
    };
    rec.start();
  };

  const filteredTasks = useMemo(() => {
    if (taskFilter === "active") return tasks.filter((t) => t.status === "active" || t.status === "suggested_done");
    if (taskFilter === "waiting_on_user") return tasks.filter((t) => t.status === "waiting_on_user");
    return tasks.filter((t) => t.status === taskFilter);
  }, [tasks, taskFilter]);

  return (
    <div className="flex h-screen bg-obsidian text-slate-100 overflow-hidden">
      {/* LEFT SIDEBAR: Agents, Groups, Topic Channels, Everything Feed */}
      <aside className="w-72 border-r border-border bg-panel flex flex-col justify-between shrink-0">
        <div className="p-4 space-y-5 overflow-y-auto">
          <div className="flex items-center justify-between">
            <div className="flex items-center gap-2.5">
              <div className="w-9 h-9 rounded-xl bg-accent/15 border border-accent/40 flex items-center justify-center text-accent">
                <Bot className="w-5 h-5" />
              </div>
              <div>
                <h1 className="text-sm font-semibold tracking-tight">Mate Agent</h1>
                <p className="text-[11px] text-slate-400">Dots + Duet v2.0.1</p>
              </div>
            </div>
            <button
              onClick={refreshAll}
              title="Refresh workspace"
              className="p-1.5 rounded-lg hover:bg-surface text-slate-400 hover:text-slate-200"
            >
              <RefreshCw className="w-4 h-4" />
            </button>
          </div>

          {/* Active LLM & Spend Telemetry */}
          {workspace && (
            <div className="rounded-xl bg-surface/80 border border-border p-3 text-xs space-y-1.5">
              <div className="flex items-center justify-between">
                <span className="text-slate-400 flex items-center gap-1.5">
                  <Cpu className="w-3.5 h-3.5 text-accent" /> Router
                </span>
                <span className={`px-2 py-0.5 rounded-full font-medium ${workspace.llm.active_provider === "gemini" ? "bg-mint/15 text-mint" : "bg-amber/15 text-amber"}`}>
                  {workspace.llm.active_provider === "gemini" ? "Gemini Primary" : workspace.llm.active_provider}
                </span>
              </div>
              <div className="flex items-center justify-between text-slate-400">
                <span>Daily Budget</span>
                <span className="text-slate-200 font-mono">
                  ${workspace.user.daily_spent_usd.toFixed(4)} / ${workspace.user.token_budget_daily.toFixed(2)}
                </span>
              </div>
            </div>
          )}

          {/* Agents + Lifecycle Controls */}
          <div className="space-y-2">
            <div className="flex items-center justify-between text-[11px] uppercase tracking-wider text-slate-400 font-semibold">
              <span>Agents</span>
              {activeAgent && (
                <div className="flex items-center gap-1">
                  <button
                    onClick={async () => {
                      await api.updateAgent(activeAgent.id, { status: activeAgent.status === "paused" ? "active" : "paused" });
                      await refreshAll();
                    }}
                    title={activeAgent.status === "paused" ? "Resume agent" : "Pause agent"}
                    className="p-1 rounded hover:bg-surface text-slate-300"
                  >
                    {activeAgent.status === "paused" ? <Play className="w-3.5 h-3.5 text-mint" /> : <Pause className="w-3.5 h-3.5 text-amber" />}
                  </button>
                  <button
                    onClick={async () => {
                      await api.rebootAgent(activeAgent.id);
                      await refreshAll();
                    }}
                    title="Reboot sandbox"
                    className="p-1 rounded hover:bg-surface text-slate-300"
                  >
                    <RefreshCw className="w-3.5 h-3.5 text-accent" />
                  </button>
                </div>
              )}
            </div>
            <div className="space-y-1">
              {(workspace?.agents || []).map((a) => (
                <button
                  key={a.id}
                  onClick={() => {
                    setSelectedAgentId(a.id);
                    const ch = workspace?.channels.find((c) => c.agent_id === a.id && !c.is_everything_feed);
                    if (ch) setSelectedChannelId(ch.id);
                  }}
                  className={`w-full text-left px-3 py-2 rounded-lg text-xs flex items-center justify-between border ${
                    activeAgent?.id === a.id
                      ? "bg-accent/15 border-accent/40 text-slate-100"
                      : "border-transparent hover:bg-surface text-slate-300"
                  }`}
                >
                  <span className="truncate font-medium">{a.name}</span>
                  <span className={`text-[10px] px-1.5 py-0.5 rounded ${a.status === "paused" ? "bg-amber/20 text-amber" : "bg-mint/15 text-mint"}`}>
                    {a.status}
                  </span>
                </button>
              ))}
            </div>
            <div className="flex gap-1.5">
              <input
                value={newAgentName}
                onChange={(e) => setNewAgentName(e.target.value)}
                placeholder="New scoped agent..."
                className="flex-1 bg-obsidian border border-border rounded-lg px-2.5 py-1.5 text-xs outline-none focus:border-accent"
              />
              <button
                onClick={async () => {
                  if (!newAgentName.trim()) return;
                  await api.createAgent(newAgentName.trim(), `Scoped assistant for ${newAgentName.trim()}`);
                  setNewAgentName("");
                  await refreshAll();
                }}
                className="px-2.5 py-1.5 rounded-lg bg-surface hover:bg-border text-xs"
              >
                <Plus className="w-3.5 h-3.5" />
              </button>
            </div>
          </div>

          {/* Channels & Everything Feed */}
          <div className="space-y-2">
            <div className="text-[11px] uppercase tracking-wider text-slate-400 font-semibold">Workspace & Channels</div>
            <div className="space-y-1">
              {agentChannels.map((c) => (
                <button
                  key={c.id}
                  onClick={() => {
                    setSelectedChannelId(c.id);
                    setActiveTab("chat");
                  }}
                  className={`w-full text-left px-3 py-2 rounded-lg text-xs flex items-center gap-2 ${
                    selectedChannelId === c.id && activeTab === "chat"
                      ? "bg-surface text-accent font-medium"
                      : "text-slate-300 hover:bg-surface/60"
                  }`}
                >
                  {c.is_everything_feed ? <Sparkles className="w-3.5 h-3.5 text-amber" /> : <Hash className="w-3.5 h-3.5 text-slate-400" />}
                  <span className="truncate">{c.is_everything_feed ? "Everything Feed" : c.name}</span>
                </button>
              ))}
            </div>
            <div className="flex gap-1.5">
              <input
                value={newChannelName}
                onChange={(e) => setNewChannelName(e.target.value)}
                placeholder="New topic channel..."
                className="flex-1 bg-obsidian border border-border rounded-lg px-2.5 py-1.5 text-xs outline-none focus:border-accent"
              />
              <button
                onClick={async () => {
                  if (!newChannelName.trim()) return;
                  const created = await api.createChannel(activeAgent?.id || "agt_primary", null, newChannelName.trim());
                  setNewChannelName("");
                  setSelectedChannelId(created.id);
                  await refreshAll();
                }}
                className="px-2.5 py-1.5 rounded-lg bg-surface hover:bg-border text-xs"
              >
                <Plus className="w-3.5 h-3.5" />
              </button>
            </div>
          </div>
        </div>

        {/* Dedicated Inbound Email Badge */}
        <div className="p-3 border-t border-border text-[11px] text-slate-400 space-y-1">
          <div className="flex items-center gap-1.5 text-slate-300 font-medium">
            <Mail className="w-3.5 h-3.5 text-mint" />
            <span>Inbox: {activeAgent?.inbound_email_handle || "mate"}</span>
          </div>
          <p className="text-[10px] text-slate-500">Whitelisted sender + SPF/DKIM enforced.</p>
        </div>
      </aside>

      {/* MAIN WORKSPACE AREA */}
      <main className="flex-1 flex flex-col min-w-0">
        {/* Top Navigation Tabs */}
        <header className="h-14 border-b border-border bg-panel/70 px-5 flex items-center justify-between shrink-0">
          <div className="flex items-center gap-2">
            {(
              [
                ["chat", "Feed & Thread", Hash],
                ["tasks", `Tasks (${tasks.length})`, FolderKanban],
                ["make", `Make (${artifacts.length})`, FileText],
                ["control", "Control & Vault", Shield],
              ] as const
            ).map(([key, label, Icon]) => (
              <button
                key={key}
                onClick={() => setActiveTab(key)}
                className={`px-3.5 py-1.5 rounded-lg text-xs font-medium flex items-center gap-2 transition ${
                  activeTab === key ? "bg-accent text-obsidian font-semibold" : "text-slate-300 hover:bg-surface"
                }`}
              >
                <Icon className="w-3.5 h-3.5" />
                {label}
              </button>
            ))}
          </div>

          <div className="flex items-center gap-2">
            {approvals.length > 0 && (
              <button
                onClick={() => setActiveTab("tasks")}
                className="px-2.5 py-1 rounded-full bg-amber/15 border border-amber/40 text-amber text-xs flex items-center gap-1.5"
              >
                <AlertTriangle className="w-3.5 h-3.5" />
                {approvals.length} Waiting Approval
              </button>
            )}
            <button
              onClick={async () => {
                await api.triggerBrief(activeAgent?.id || "agt_primary");
                setActiveTab("chat");
                await refreshAll();
              }}
              className="px-3 py-1.5 rounded-lg bg-surface hover:bg-border border border-border text-xs flex items-center gap-1.5"
            >
              <Sparkles className="w-3.5 h-3.5 text-amber" /> Morning Brief
            </button>
            <button
              onClick={async () => {
                const sess = await api.startSandbox(activeAgent?.id || "agt_primary", browseUrl, browseGoal);
                setActiveTakeover(sess);
                await refreshAll();
              }}
              className="px-3 py-1.5 rounded-lg bg-surface hover:bg-border border border-border text-xs flex items-center gap-1.5"
            >
              <Monitor className="w-3.5 h-3.5 text-accent" /> Browser Take Over
            </button>
          </div>
        </header>

        {errorBanner && (
          <div className="bg-danger/15 border-b border-danger/30 px-5 py-2 text-xs text-danger flex items-center justify-between">
            <span>{errorBanner}</span>
            <button onClick={() => setErrorBanner(null)} className="underline">Dismiss</button>
          </div>
        )}

        {/* TAB 1: CHAT & APPROVALS STREAM */}
        {activeTab === "chat" && (
          <div className="flex-1 flex flex-col min-h-0">
            <div className="flex-1 overflow-y-auto p-5 space-y-4">
              {approvals.map((app) => (
                <div key={app.id} className="rounded-xl border border-amber/40 bg-amber/5 p-4 space-y-2.5">
                  <div className="flex items-center justify-between">
                    <div className="flex items-center gap-2 text-xs font-semibold text-amber">
                      <Shield className="w-4 h-4" />
                      Approval Required: {app.action_type} -&gt; {app.destination}
                    </div>
                    <span className="text-[11px] font-mono text-slate-400">{app.id}</span>
                  </div>
                  {app.recipients?.length > 0 && (
                    <div className="text-xs text-slate-300">Recipients: {app.recipients.join(", ")}</div>
                  )}
                  <textarea
                    value={approvalEditMap[app.id] ?? app.payload_preview}
                    onChange={(e) => setApprovalEditMap((prev) => ({ ...prev, [app.id]: e.target.value }))}
                    rows={2}
                    className="w-full rounded-lg bg-obsidian border border-border p-2.5 text-xs text-slate-100 outline-none focus:border-accent"
                  />
                  <div className="flex items-center gap-2">
                    <button
                      onClick={async () => {
                        await api.decideApproval(app.id, "approved", approvalEditMap[app.id]);
                        await refreshAll();
                      }}
                      className="px-3 py-1.5 rounded-lg bg-mint text-obsidian text-xs font-semibold flex items-center gap-1"
                    >
                      <CheckCircle2 className="w-3.5 h-3.5" /> Approve & Execute
                    </button>
                    <button
                      onClick={async () => {
                        await api.decideApproval(app.id, "rejected", undefined, "Rejected in workspace");
                        await refreshAll();
                      }}
                      className="px-3 py-1.5 rounded-lg bg-danger/20 text-danger text-xs font-medium flex items-center gap-1"
                    >
                      <XCircle className="w-3.5 h-3.5" /> Reject
                    </button>
                  </div>
                </div>
              ))}

              {messages.length === 0 ? (
                <div className="rounded-2xl border border-border bg-panel/60 p-8 text-center max-w-xl mx-auto mt-10 space-y-3">
                  <Bot className="w-10 h-10 text-accent mx-auto" />
                  <h2 className="text-base font-semibold">Workspace Ready</h2>
                  <p className="text-xs text-slate-400">
                    Ask Mate to execute multi-step workflows, create cited deliverables in Make, or type <code className="text-accent">/</code> for slash commands.
                  </p>
                </div>
              ) : (
                messages.map((m) => (
                  <div key={m.id} className={`flex ${m.role === "user" ? "justify-end" : "justify-start"}`}>
                    <div
                      className={`max-w-2xl rounded-2xl px-4 py-3 text-sm space-y-1.5 border ${
                        m.role === "user"
                          ? "bg-accent/15 border-accent/35 text-slate-100"
                          : "bg-panel border-border text-slate-200"
                      }`}
                    >
                      <div className="flex items-center justify-between gap-4 text-[11px] text-slate-400">
                        <span className="font-medium uppercase">{m.role}</span>
                        {m.metadata?.provider && (
                          <span className="font-mono text-accent">
                            {m.metadata.provider}{m.metadata.failover_used ? " (failover)" : ""}
                          </span>
                        )}
                      </div>
                      <pre className="whitespace-pre-wrap font-sans text-sm leading-relaxed">{m.content}</pre>
                    </div>
                  </div>
                ))
              )}
            </div>

            {/* Composer + Slash Command Autocomplete */}
            <div className="p-4 border-t border-border bg-panel/80 relative">
              {autocompleteItems.length > 0 && (
                <div className="absolute bottom-20 left-4 right-4 max-w-2xl rounded-xl border border-border bg-surface shadow-2xl p-2 space-y-1 z-20">
                  {autocompleteItems.map((c) => (
                    <button
                      key={c.command}
                      onClick={() => setComposer(`${c.command} `)}
                      className="w-full text-left px-3 py-1.5 rounded-lg hover:bg-panel flex items-center justify-between text-xs"
                    >
                      <span className="font-mono text-accent font-medium">{c.usage}</span>
                      <span className="text-slate-400 truncate ml-3">{c.description}</span>
                    </button>
                  ))}
                </div>
              )}

              <form onSubmit={handleSend} className="flex items-center gap-2">
                <button
                  type="button"
                  onClick={startVoiceDictation}
                  title="Voice dictation"
                  className="p-2.5 rounded-xl bg-surface border border-border hover:border-accent text-slate-300"
                >
                  <Mic className="w-4 h-4" />
                </button>
                <input
                  value={composer}
                  onChange={(e) => setComposer(e.target.value)}
                  placeholder="Message Mate or type / for commands (/tasks, /brief, /remember, /rules, /browse)..."
                  className="flex-1 bg-obsidian border border-border rounded-xl px-4 py-2.5 text-sm outline-none focus:border-accent"
                />
                <button
                  type="submit"
                  disabled={sending}
                  className="px-4 py-2.5 rounded-xl bg-accent text-obsidian font-semibold text-sm flex items-center gap-1.5 hover:opacity-90 disabled:opacity-50"
                >
                  <Send className="w-4 h-4" /> Send
                </button>
              </form>
            </div>
          </div>
        )}

        {/* TAB 2: TASKS BOARD (HUMAN-ONLY DONE LOCK) */}
        {activeTab === "tasks" && (
          <div className="flex-1 overflow-y-auto p-6 space-y-5">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                {(
                  [
                    ["active", "Active / Suggested Done"],
                    ["waiting_on_user", "Waiting on You"],
                    ["done", "History (Human Verified Done)"],
                  ] as const
                ).map(([k, lbl]) => (
                  <button
                    key={k}
                    onClick={() => setTaskFilter(k)}
                    className={`px-3 py-1.5 rounded-lg text-xs font-medium ${
                      taskFilter === k ? "bg-surface border border-accent text-accent" : "text-slate-400 hover:bg-surface"
                    }`}
                  >
                    {lbl}
                  </button>
                ))}
              </div>
              <span className="text-xs text-slate-400 flex items-center gap-1.5">
                <Lock className="w-3.5 h-3.5 text-mint" /> Only a human click transitions tasks to Done.
              </span>
            </div>

            <div className="grid gap-3">
              {filteredTasks.map((t) => (
                <div key={t.id} className="rounded-xl border border-border bg-panel p-4 space-y-3">
                  <div className="flex items-center justify-between gap-4">
                    <div>
                      <div className="text-sm font-semibold">{t.title}</div>
                      <div className="text-xs text-slate-400 font-mono">{t.id} • {t.status}</div>
                    </div>
                    {t.status !== "done" && (
                      <button
                        onClick={async () => {
                          await api.completeTask(t.id);
                          await refreshAll();
                        }}
                        className="px-3 py-1.5 rounded-lg bg-mint text-obsidian text-xs font-semibold flex items-center gap-1.5"
                      >
                        <CheckCircle2 className="w-3.5 h-3.5" /> Complete (Human Lock)
                      </button>
                    )}
                  </div>
                  <div className="space-y-1.5">
                    {(t.subtasks || []).map((s: any) => (
                      <div key={s.id} className="text-xs rounded-lg bg-obsidian border border-border px-3 py-2 flex items-center justify-between">
                        <span>{s.title}</span>
                        <span className={`font-mono px-2 py-0.5 rounded ${
                          s.status === "completed" ? "bg-mint/15 text-mint" : s.status === "waiting_on_user" ? "bg-amber/15 text-amber" : "bg-danger/15 text-danger"
                        }`}>
                          {s.status}
                        </span>
                      </div>
                    ))}
                  </div>
                </div>
              ))}
            </div>
          </div>
        )}

        {/* TAB 3: MAKE ARTIFACT STUDIO + SOURCE CITATIONS */}
        {activeTab === "make" && (
          <div className="flex-1 flex min-h-0">
            <div className="w-64 border-r border-border bg-panel/40 p-3 space-y-1.5 overflow-y-auto">
              <div className="text-[11px] uppercase tracking-wider text-slate-400 font-semibold px-2 py-1">Deliverables</div>
              {artifacts.map((a) => (
                <button
                  key={a.id}
                  onClick={() => setSelectedArtifactId(a.id)}
                  className={`w-full text-left px-3 py-2 rounded-lg text-xs flex items-center justify-between ${
                    selectedArtifact?.id === a.id ? "bg-surface text-accent" : "text-slate-300 hover:bg-surface/50"
                  }`}
                >
                  <span className="truncate">{a.title}</span>
                  <span className="text-[10px] font-mono text-slate-400">v{a.version}</span>
                </button>
              ))}
            </div>
            <div className="flex-1 p-5 flex flex-col gap-4 overflow-y-auto">
              {selectedArtifact ? (
                <>
                  <div className="flex items-center justify-between">
                    <div>
                      <h2 className="text-base font-semibold">{selectedArtifact.title}</h2>
                      <p className="text-xs text-slate-400">
                        Version {selectedArtifact.version} • Last edited by {selectedArtifact.last_edited_by} (human edits preserved across revisions)
                      </p>
                    </div>
                    <button
                      onClick={async () => {
                        await api.editArtifact(selectedArtifact.id, artifactDraft);
                        await refreshAll();
                      }}
                      className="px-3.5 py-1.5 rounded-lg bg-accent text-obsidian text-xs font-semibold"
                    >
                      Save Human Version
                    </button>
                  </div>
                  <textarea
                    value={artifactDraft}
                    onChange={(e) => setArtifactDraft(e.target.value)}
                    rows={14}
                    className="w-full rounded-xl bg-panel border border-border p-4 font-mono text-xs text-slate-100 outline-none focus:border-accent"
                  />
                  <div className="rounded-xl border border-border bg-panel p-4 space-y-2">
                    <div className="text-xs font-semibold text-slate-300">Verifiable Source Citations</div>
                    {(selectedArtifact.citations || []).map((c: any, idx: number) => (
                      <div key={idx} className="text-xs text-slate-400 flex items-center gap-2">
                        <span className="text-accent font-mono">{c.ref || `[${idx + 1}]`}</span>
                        <span className="text-slate-200">{c.source}:{c.id}</span>
                        <span className="truncate">— {c.excerpt}</span>
                      </div>
                    ))}
                  </div>
                </>
              ) : (
                <div className="text-sm text-slate-400">No Make artifacts yet. Ask Mate to prepare a brief or report.</div>
              )}
            </div>
          </div>
        )}

        {/* TAB 4: CONTROL, POLICY, ZERO-EXPOSURE VAULT, CONNECTORS, MEMORY & AUDIT */}
        {activeTab === "control" && (
          <div className="flex-1 overflow-y-auto p-6 grid grid-cols-1 lg:grid-cols-2 gap-5">
            {/* 4-Tier Permission Rules */}
            <section className="rounded-xl border border-border bg-panel p-4 space-y-3">
              <div className="flex items-center justify-between">
                <h3 className="text-sm font-semibold flex items-center gap-2">
                  <Shield className="w-4 h-4 text-accent" /> 4-Tier Policy & Hard Off-Limits
                </h3>
                <span className="text-[11px] text-slate-400">Bank wires/trading/2FA hardcoded blocked</span>
              </div>
              <div className="space-y-2 max-h-60 overflow-y-auto">
                {rules.map((r) => (
                  <div key={r.id} className="flex items-center justify-between bg-obsidian border border-border rounded-lg px-3 py-2 text-xs">
                    <span className="font-mono text-slate-200">{r.connector_or_action}</span>
                    <select
                      value={r.policy}
                      onChange={async (e) => {
                        await api.upsertRule(r.connector_or_action, e.target.value);
                        await refreshAll();
                      }}
                      className="bg-surface border border-border rounded px-2 py-1 text-xs"
                    >
                      <option value="auto">auto</option>
                      <option value="explicit">explicit</option>
                      <option value="ask">ask</option>
                      <option value="handoff">handoff</option>
                    </select>
                  </div>
                ))}
              </div>
            </section>

            {/* Zero-Exposure Vault */}
            <section className="rounded-xl border border-border bg-panel p-4 space-y-3">
              <h3 className="text-sm font-semibold flex items-center gap-2">
                <KeyRound className="w-4 h-4 text-mint" /> Zero-Exposure Credential Vault (AES-256-GCM)
              </h3>
              <div className="space-y-2 max-h-36 overflow-y-auto">
                {vaultSecrets.map((s) => (
                  <div key={s.id} className="flex items-center justify-between bg-obsidian border border-border rounded-lg px-3 py-2 text-xs">
                    <div>
                      <span className="font-mono text-mint">{s.handle}</span>
                      <span className="text-slate-400 ml-2">({s.domain_or_connector})</span>
                    </div>
                    <button
                      onClick={async () => {
                        await api.revokeVault(s.label);
                        await refreshAll();
                      }}
                      className="text-danger hover:underline flex items-center gap-1"
                    >
                      <Trash2 className="w-3.5 h-3.5" /> Revoke
                    </button>
                  </div>
                ))}
              </div>
              <div className="grid grid-cols-2 gap-2">
                <input value={vaultLabel} onChange={(e) => setVaultLabel(e.target.value)} placeholder="label (github_login)" className="bg-obsidian border border-border rounded-lg px-2.5 py-1.5 text-xs" />
                <input value={vaultDomain} onChange={(e) => setVaultDomain(e.target.value)} placeholder="domain (github.com)" className="bg-obsidian border border-border rounded-lg px-2.5 py-1.5 text-xs" />
                <input value={vaultUser} onChange={(e) => setVaultUser(e.target.value)} placeholder="username" className="bg-obsidian border border-border rounded-lg px-2.5 py-1.5 text-xs" />
                <input type="password" value={vaultPass} onChange={(e) => setVaultPass(e.target.value)} placeholder="secret value" className="bg-obsidian border border-border rounded-lg px-2.5 py-1.5 text-xs" />
              </div>
              <button
                onClick={async () => {
                  if (!vaultLabel || !vaultDomain || !vaultPass) return;
                  await api.addVault(vaultLabel, vaultDomain, vaultUser, vaultPass);
                  setVaultLabel(""); setVaultDomain(""); setVaultUser(""); setVaultPass("");
                  await refreshAll();
                }}
                className="px-3 py-1.5 rounded-lg bg-mint text-obsidian text-xs font-semibold"
              >
                Encrypt & Save Handle
              </button>
            </section>

            {/* Split Read/Write MCP Connectors */}
            <section className="rounded-xl border border-border bg-panel p-4 space-y-3">
              <h3 className="text-sm font-semibold flex items-center gap-2">
                <Globe className="w-4 h-4 text-accent" /> MCP Connectors (Split Read / Write Scopes)
              </h3>
              <div className="grid grid-cols-2 gap-2">
                {connectors.map((c) => (
                  <div key={c.id} className="bg-obsidian border border-border rounded-lg p-2.5 text-xs flex items-center justify-between">
                    <div>
                      <div className="font-medium">{c.name}</div>
                      <div className="text-[10px] text-slate-400">Read: Auto | Write: Policy</div>
                    </div>
                    <button
                      onClick={async () => {
                        if (c.connected) await api.disconnectApp(c.id);
                        else await api.connectApp(c.id);
                        await refreshAll();
                      }}
                      className={`px-2 py-1 rounded text-[11px] font-medium ${c.connected ? "bg-mint/15 text-mint" : "bg-surface text-slate-300"}`}
                    >
                      {c.connected ? "Connected" : "Connect"}
                    </button>
                  </div>
                ))}
              </div>
            </section>

            {/* Privacy, Cross-Chat Search, Quiet Hours & Audit Log */}
            <section className="rounded-xl border border-border bg-panel p-4 space-y-3">
              <h3 className="text-sm font-semibold flex items-center gap-2">
                <Activity className="w-4 h-4 text-amber" /> Privacy, Memory & Audit Trail
              </h3>
              {workspace && (
                <div className="flex items-center justify-between bg-obsidian border border-border rounded-lg px-3 py-2 text-xs">
                  <span>Cross-Chat Memory Retrieval</span>
                  <button
                    onClick={async () => {
                      await api.updateSettings({ search_chats_enabled: !workspace.user.search_chats_enabled });
                      await refreshAll();
                    }}
                    className={`px-2.5 py-1 rounded font-semibold ${workspace.user.search_chats_enabled ? "bg-mint/20 text-mint" : "bg-surface text-slate-400"}`}
                  >
                    {workspace.user.search_chats_enabled ? "ENABLED" : "ISOLATED (OFF)"}
                  </button>
                </div>
              )}
              <div className="space-y-1.5 max-h-40 overflow-y-auto">
                {audit.logs.slice(0, 8).map((l) => (
                  <div key={l.id} className="bg-obsidian border border-border rounded-lg px-2.5 py-1.5 text-[11px] flex items-center justify-between">
                    <span className="truncate max-w-xs">{l.tool_name}: {l.input_summary}</span>
                    <span className="font-mono text-mint shrink-0 ml-2">{l.verification_status} • {l.provider_used}</span>
                  </div>
                ))}
              </div>
              <div className="space-y-1.5 bg-obsidian border border-border rounded-lg p-2.5">
                <div className="text-[11px] font-medium text-slate-300">Cloud Browser Sandbox ({sandboxSessions.length} active)</div>
                <div className="flex gap-1.5">
                  <input value={browseUrl} onChange={(e) => setBrowseUrl(e.target.value)} placeholder="URL..." className="flex-1 bg-panel border border-border rounded px-2 py-1 text-xs" />
                  <input value={browseGoal} onChange={(e) => setBrowseGoal(e.target.value)} placeholder="Goal..." className="flex-1 bg-panel border border-border rounded px-2 py-1 text-xs" />
                  <button
                    onClick={async () => {
                      const sess = await api.startSandbox(activeAgent?.id || "agt_primary", browseUrl, browseGoal);
                      setActiveTakeover(sess);
                      await refreshAll();
                    }}
                    className="px-2.5 py-1 rounded bg-accent text-obsidian text-xs font-semibold"
                  >
                    Launch
                  </button>
                </div>
              </div>
              <div className="text-[11px] text-slate-400 flex items-center gap-2 pt-1">
                <Terminal className="w-3.5 h-3.5" />
                <span>CLI TUI / Local Bridge: <code>python cli/agent_cli.py</code> ({memories.length} stored memories)</span>
              </div>
            </section>
          </div>
        )}
      </main>

      {/* LIVE BROWSER TAKE OVER MODAL */}
      {activeTakeover && (
        <div className="fixed inset-0 bg-black/75 backdrop-blur-sm flex items-center justify-center p-6 z-50">
          <div className="w-full max-w-3xl rounded-2xl border border-border bg-panel p-5 space-y-4 shadow-2xl">
            <div className="flex items-center justify-between">
              <div>
                <h3 className="text-base font-semibold flex items-center gap-2">
                  <Monitor className="w-4 h-4 text-accent" /> Live Cloud Browser — {activeTakeover.url}
                </h3>
                <p className="text-xs text-slate-400">
                  Control Owner: <span className="text-accent font-mono">{activeTakeover.control_owner}</span> • {activeTakeover.takeover_reason || activeTakeover.goal}
                </p>
              </div>
              <button onClick={() => setActiveTakeover(null)} className="text-xs text-slate-400 hover:text-slate-100">Close</button>
            </div>
            <div className="h-64 rounded-xl border border-border bg-obsidian flex flex-col items-center justify-center p-4 text-center space-y-2">
              <ChevronRight className="w-8 h-8 text-accent" />
              <div className="text-xs font-mono text-slate-300">{activeTakeover.novnc_url}</div>
              <p className="text-xs text-slate-400 max-w-md">
                Live noVNC Playwright Chromium viewport. Click Take Over to pause agent automation during login/2FA/CAPTCHA, then click Done to resume.
              </p>
            </div>
            <div className="flex items-center gap-2 justify-end">
              <button
                onClick={async () => {
                  const res = await api.sandboxTakeOver(activeTakeover.session_id);
                  setActiveTakeover(res);
                }}
                className="px-4 py-2 rounded-lg bg-amber text-obsidian text-xs font-semibold"
              >
                Take Over
              </button>
              <button
                onClick={async () => {
                  const res = await api.sandboxDone(activeTakeover.session_id);
                  setActiveTakeover(res);
                  setActiveTakeover(null);
                  await refreshAll();
                }}
                className="px-4 py-2 rounded-lg bg-mint text-obsidian text-xs font-semibold"
              >
                Done (Return Control to Agent)
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
