import type { Metadata } from "next";
import "./globals.css";

export const metadata: Metadata = {
  title: "Mate Agent — Proactive AI Workspace",
  description: "Always-on personal AI agent with channels, non-blocking tasks, cited artifacts, live browser takeover, and zero-exposure vault.",
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="en" className="dark">
      <body className="bg-obsidian text-slate-100 antialiased min-h-screen">{children}</body>
    </html>
  );
}
