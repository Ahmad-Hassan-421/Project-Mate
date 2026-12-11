export const API_BASE = (process.env.NEXT_PUBLIC_API_URL || "http://127.0.0.1:8000").replace(/\/+$/, "");

async function apiFetch<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(`${API_BASE}${path}`, {
    ...init,
    headers: {
      "Content-Type": "application/json",
      ...(init?.headers || {}),
    },
    cache: "no-store",
  });
  if (!res.ok) {
    const errText = await res.text().catch(() => res.statusText);
    throw new Error(errText || `HTTP ${res.status}`);
  }
  return res.json() as Promise<T>;
}

export interface WorkspaceAgent {
  id: string;
  name: string;
  system_prompt: string;
  inbound_email_handle: string;
  status: string;
  is_shared: boolean;
  sandbox_container_id?: string | null;
}

export interface WorkspaceGroup {
  id: string;
  name: string;
  sort_order: number;
  is_collapsed: boolean;
}

export interface WorkspaceChannel {
  id: string;
  agent_id: string;
  group_id: string | null;
  name: string;
  topic_instructions: string;
  is_everything_feed: boolean;
}

export interface WorkspaceData {
  user: {
    id: string;
    email: string;
    timezone: string;
    token_budget_daily: number;
    daily_spent_usd: number;
    search_chats_enabled: boolean;
    quiet_hours: { enabled?: boolean; start?: string; end?: string };
    poll_cadence_minutes: number;
  };
  agents: WorkspaceAgent[];
  groups: WorkspaceGroup[];
  channels: WorkspaceChannel[];
  llm: {
    active_provider: string;
    primary: string;
    fallback: string;
    gemini_configured: boolean;
    groq_configured: boolean;
    failover_switches: number;
  };
  bridge: { connected: boolean; devices: string[] };
}

export const api = {
  getWorkspace: () => apiFetch<WorkspaceData>("/api/workspace"),
  getMessages: (channelId: string) => apiFetch<{ messages: any[] }>(`/api/channels/${channelId}/messages`),
  sendMessage: (agent_id: string, channel_id: string, content: string) =>
    apiFetch<any>("/api/messages", { method: "POST", body: JSON.stringify({ agent_id, channel_id, content }) }),
  reactMessage: (messageId: string, emoji: string) =>
    apiFetch<any>(`/api/messages/${messageId}/react`, { method: "POST", body: JSON.stringify({ emoji }) }),
  autocomplete: (q: string) => apiFetch<{ items: { command: string; usage: string; description: string }[] }>(`/api/commands/autocomplete?q=${encodeURIComponent(q)}`),
  getTasks: () => apiFetch<{ tasks: any[] }>("/api/tasks"),
  createTask: (agent_id: string, channel_id: string, description: string) =>
    apiFetch<any>("/api/tasks", { method: "POST", body: JSON.stringify({ agent_id, channel_id, description }) }),
  completeTask: (taskId: string) => apiFetch<any>(`/api/tasks/${taskId}/complete`, { method: "POST" }),
  getApprovals: () => apiFetch<{ approvals: any[] }>("/api/approvals?status=pending"),
  decideApproval: (id: string, decision: "approved" | "rejected", edited_payload?: string, reason?: string) =>
    apiFetch<any>(`/api/approvals/${id}/decide`, { method: "POST", body: JSON.stringify({ decision, edited_payload, reason }) }),
  getArtifacts: () => apiFetch<{ artifacts: any[] }>("/api/artifacts"),
  editArtifact: (id: string, content: string, title?: string) =>
    apiFetch<any>(`/api/artifacts/${id}`, { method: "PATCH", body: JSON.stringify({ content, title }) }),
  getMemories: () => apiFetch<{ memories: any[] }>("/api/memories"),
  addMemory: (content: string, scope = "global_fact", agent_id?: string) =>
    apiFetch<any>("/api/memories", { method: "POST", body: JSON.stringify({ content, scope, agent_id }) }),
  deleteMemory: (id: string) => apiFetch<any>(`/api/memories/${id}`, { method: "DELETE" }),
  getRules: () => apiFetch<{ rules: any[] }>("/api/rules"),
  upsertRule: (connector_or_action: string, policy: string) =>
    apiFetch<any>("/api/rules", { method: "POST", body: JSON.stringify({ connector_or_action, policy }) }),
  getVault: () => apiFetch<{ secrets: any[] }>("/api/vault"),
  addVault: (label: string, domain_or_connector: string, username: string, password: string) =>
    apiFetch<any>("/api/vault", {
      method: "POST",
      body: JSON.stringify({ label, domain_or_connector, payload: { username, password }, require_confirm_new_domain: true }),
    }),
  revokeVault: (label: string) => apiFetch<any>(`/api/vault/${encodeURIComponent(label)}`, { method: "DELETE" }),
  getConnectors: () => apiFetch<{ connectors: any[] }>("/api/connectors"),
  connectApp: (name: string) => apiFetch<any>(`/api/connectors/${encodeURIComponent(name)}/connect`, { method: "POST" }),
  disconnectApp: (name: string) => apiFetch<any>(`/api/connectors/${encodeURIComponent(name)}/disconnect`, { method: "POST" }),
  getAudit: () => apiFetch<{ daily_spent_usd: number; total_tokens: number; logs: any[] }>("/api/audit"),
  triggerBrief: (agentId: string) => apiFetch<any>(`/api/proactive/brief?agent_id=${encodeURIComponent(agentId)}`, { method: "POST" }),
  updateSettings: (payload: Record<string, any>) => apiFetch<any>("/api/settings", { method: "PATCH", body: JSON.stringify(payload) }),
  createAgent: (name: string, system_prompt: string) =>
    apiFetch<any>("/api/agents", { method: "POST", body: JSON.stringify({ name, system_prompt }) }),
  updateAgent: (id: string, payload: Record<string, any>) =>
    apiFetch<any>(`/api/agents/${id}`, { method: "PATCH", body: JSON.stringify(payload) }),
  rebootAgent: (id: string) => apiFetch<any>(`/api/agents/${id}/reboot`, { method: "POST" }),
  createGroup: (name: string) => apiFetch<any>("/api/groups", { method: "POST", body: JSON.stringify({ name }) }),
  createChannel: (agent_id: string, group_id: string | null, name: string) =>
    apiFetch<any>("/api/channels", { method: "POST", body: JSON.stringify({ agent_id, group_id, name }) }),
  getSandboxSessions: () => apiFetch<{ sessions: any[] }>("/api/sandbox/sessions"),
  startSandbox: (agent_id: string, url: string, goal: string) =>
    apiFetch<any>("/api/sandbox/start", { method: "POST", body: JSON.stringify({ agent_id, url, goal }) }),
  sandboxTakeOver: (sid: string) => apiFetch<any>(`/api/sandbox/${sid}/takeover`, { method: "POST" }),
  sandboxDone: (sid: string, save_vault_label?: string, domain?: string, username?: string, password?: string) =>
    apiFetch<any>(`/api/sandbox/${sid}/done`, {
      method: "POST",
      body: JSON.stringify(
        save_vault_label && password
          ? { save_vault_label, domain, secret_payload: { username: username || "", password } }
          : {}
      ),
    }),
};
